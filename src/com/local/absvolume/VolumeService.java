package com.local.absvolume;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.os.IBinder;
import android.util.Log;

import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Держит программное ослабление звука (DynamicsProcessing) на общем выходе
 * (сессия 0) и на сессиях плееров, которые сообщают о себе. Это даёт тот же
 * эффект, что «Отключить абсолютный уровень громкости»: телефон сам делает
 * звук тише минимального шага наушников.
 */
public class VolumeService extends Service {
    static final String TAG = "AbsVolume";
    static final String PREFS = "settings";
    static final String KEY_ENABLED = "enabled";
    static final String KEY_ATTEN = "atten_db";   // 0..MAX_ATTEN, положительное число = на сколько дБ тише
    static final float MAX_ATTEN = 60f;
    static final float STEP = 0.1f;

    // Единая шкала 0..1: нижняя часть — тише минимального шага (шаг 1 + ослабление
    // до LOW_DB), верхняя — системные шаги 1..max, между шагами плавно добивается
    // ослаблением, поэтому шагов не слышно.
    static final float LOW = 0.30f;
    static final float LOW_DB = 45f;
    static final float STEP_DB = 2.0f;
    static volatile VolumeService instance;

    /** Позиция ползунка -> {системный шаг, ослабление дБ}. */
    static float[] toState(float p, int max) {
        if (p <= 0.003f) return new float[]{0, 0};
        if (p < LOW) return new float[]{1, LOW_DB * (1f - p / LOW)};
        float L = 1f + (p - LOW) / (1f - LOW) * (max - 1);
        int st = (int) Math.ceil(L - 1e-4f);
        return new float[]{st, (st - L) * STEP_DB};
    }

    /** {системный шаг, ослабление} -> позиция ползунка. */
    static float fromState(int st, float a, int max) {
        if (st <= 0) return 0f;
        if (st == 1) return LOW * (1f - Math.min(a, LOW_DB) / LOW_DB);
        float L = st - Math.min(a, STEP_DB) / STEP_DB;
        return LOW + (L - 1f) / (max - 1) * (1f - LOW);
    }

    /** Установить общую громкость по позиции единой шкалы. */
    static void setLevel(Context c, float p) {
        AudioManager am = c.getSystemService(AudioManager.class);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        float[] st = toState(Math.max(0f, Math.min(1f, p)), max);
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != (int) st[0]) {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, (int) st[0], 0);
        }
        setAtten(c, st[1]);
        VolumeService svc = instance;
        if (svc != null) svc.refreshGain(); else apply(c);
    }

    static float level(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        return fromState(am.getStreamVolume(AudioManager.STREAM_MUSIC), atten(c),
                am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
    }

    private long lastNotif;
    void refreshGain() {
        updateGain();
        long now = System.currentTimeMillis();
        if (now - lastNotif > 300) {
            lastNotif = now;
            getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification());
        }
    }

    static final String ACTION_APPLY = "com.local.absvolume.APPLY";
    static final String ACTION_QUIETER = "com.local.absvolume.QUIETER";
    static final String ACTION_LOUDER = "com.local.absvolume.LOUDER";
    static final String ACTION_DISABLE = "com.local.absvolume.DISABLE";
    static final String ACTION_STATE_CHANGED = "com.local.absvolume.STATE_CHANGED";

    private static final String CHANNEL = "volume";
    private static final int NOTIF_ID = 1;

    private final Map<Integer, DynamicsProcessing> effects = new HashMap<>();
    private BroadcastReceiver sessionReceiver;
    private final Set<Integer> scanned = new HashSet<>();
    private final Map<Integer, Long> missingSince = new HashMap<>();
    private volatile int players;
    /** Шаг номеров сессий в AudioFlinger (AUDIO_UNIQUE_ID_USE_MAX). */
    private static final int SESSION_ID_STEP = 8;
    /** Сколько будущих сессий держать с ослаблением наготове. */
    private static final int AHEAD = 8;
    private static final long MISSING_GRACE_MS = 2000;
    private HandlerThread worker;
    private Handler bg;
    private AudioManager.AudioPlaybackCallback playbackCb;
    static volatile boolean dumpAllowed = true;
    private static final Pattern CFG = Pattern.compile(
            "^(?:\\(not logged\\))?\\s*AudioPlaybackConfiguration piid:\\d+.*?usage=(\\w+).*?sessionId:(\\d+)");
    static volatile String lastStatus = "";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    static boolean isEnabled(Context c) {
        return prefs(c).getBoolean(KEY_ENABLED, false);
    }

    static float atten(Context c) {
        return prefs(c).getFloat(KEY_ATTEN, 10f);
    }

    static void setAtten(Context c, float v) {
        v = Math.max(0f, Math.min(MAX_ATTEN, Math.round(v / STEP) * STEP));
        prefs(c).edit().putFloat(KEY_ATTEN, v).apply();
    }

    static void setEnabled(Context c, boolean on) {
        if (on) {
            // привести ослабление в соответствие с единой шкалой
            AudioManager am = c.getSystemService(AudioManager.class);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            setAtten(c, toState(level(c), max)[1]);
        }
        prefs(c).edit().putBoolean(KEY_ENABLED, on).apply();
        Intent i = new Intent(c, VolumeService.class).setAction(on ? ACTION_APPLY : ACTION_DISABLE);
        if (on) c.startForegroundService(i); else c.startService(i);
    }

    static void apply(Context c) {
        if (isEnabled(c)) {
            c.startForegroundService(new Intent(c, VolumeService.class).setAction(ACTION_APPLY));
        }
    }

    static String formatDb(float atten) {
        if (atten <= 0f) return "0 дБ";
        return String.format(Locale.US, "−%.1f дБ", atten);
    }

    static int percentOf(float atten) {
        return Math.round((float) Math.pow(10, -atten / 20.0) * 100f);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "dBTune", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);

        sessionReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int session = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR);
                if (session <= 0) return;
                if (AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(intent.getAction())) {
                    attach(session);
                    updateGain();
                } else {
                    detach(session);
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
        f.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
        registerReceiver(sessionReceiver, f, RECEIVER_EXPORTED);

        worker = new HandlerThread("sessions");
        worker.start();
        bg = new Handler(worker.getLooper());
        playbackCb = new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                bg.removeCallbacks(scanTask);
                bg.post(scanTask);
            }
        };
        getSystemService(AudioManager.class).registerAudioPlaybackCallback(playbackCb, bg);
    }

    private final Runnable scanTask = this::scanSessions;
    private final Runnable cleanupTask = this::scanSessions;

    /**
     * Находит сессии плееров (YouTube, Spotify…) через dumpsys audio.
     * Нужно разрешение DUMP: adb shell pm grant com.local.absvolume android.permission.DUMP
     */
    private void scanSessions() {
        if (!isEnabled(this)) return;
        // Номер берём ДО снимка: всё, что больше него, на момент снимка ещё не существовало.
        int base = getSystemService(AudioManager.class).generateAudioSessionId();
        Set<Integer> media = new HashSet<>();
        Set<Integer> other = new HashSet<>();
        boolean ok = false;
        try {
            Process p = new ProcessBuilder("dumpsys", "audio").redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.contains("Permission Denial")) break;
                    // Конец списка текущих плееров. Останавливаться на первой «чужой» строке
                    // нельзя: внутри списка встречаются строки другого вида.
                    if (ok && line.contains("ducked players")) break;
                    Matcher m = CFG.matcher(line);
                    if (!m.find()) continue;
                    ok = true;
                    int sid = Integer.parseInt(m.group(2));
                    if (sid > 0) (isMediaUsage(m.group(1)) ? media : other).add(sid);
                }
            }
            p.destroy();
        } catch (Throwable t) {
            Log.w(TAG, "dumpsys failed", t);
        }
        dumpAllowed = ok;
        boolean rescan = false;
        synchronized (effects) {
            if (!isEnabled(this)) return;
            Set<Integer> keep = new HashSet<>(media);
            // Instagram и подобные создают новую сессию на каждый ролик и начинают играть через
            // несколько мс. Номера сессий идут подряд, поэтому цепляемся к следующим заранее.
            // Без списка плееров заранее не цепляемся: нечем отличить музыку от звонка.
            if (ok && base > 0) {
                for (int k = 1; k <= AHEAD; k++) keep.add(base + k * SESSION_ID_STEP);
            }
            keep.removeAll(other); // звонки, будильники и уведомления не приглушаем
            long now = SystemClock.elapsedRealtime();
            for (Integer sid : new HashSet<>(scanned)) {
                if (keep.contains(sid)) { missingSince.remove(sid); continue; }
                // Плеер мог взять номер, но ещё не попасть в список: даём ему немного времени.
                Long since = missingSince.get(sid);
                if (!other.contains(sid) && ok && (since == null || now - since < MISSING_GRACE_MS)) {
                    if (since == null) missingSince.put(sid, now);
                    rescan = true;
                    continue;
                }
                detach(sid);
                scanned.remove(sid);
                missingSince.remove(sid);
            }
            for (Integer sid : keep) attachNow(sid);
            players = media.size();
        }
        if (rescan) {
            bg.removeCallbacks(cleanupTask);
            bg.postDelayed(cleanupTask, MISSING_GRACE_MS + 200);
        }
        updateGain();
        updateStatus();
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
    }

    static boolean isMediaUsage(String u) {
        return u.equals("USAGE_MEDIA") || u.equals("USAGE_GAME") || u.equals("USAGE_UNKNOWN");
    }

    /** Подключить ослабление к сессии плеера, если ещё нет. true — если подключили сейчас. */
    private boolean attachNow(int sid) {
        synchronized (effects) {
            if (effects.containsKey(sid)) return false;
            attach(sid);
            if (!effects.containsKey(sid)) return false;
            scanned.add(sid);
            return true;
        }
    }

    private void updateStatus() {
        lastStatus = dumpAllowed
                ? "Ослабление действует на плееров: " + players
                : "Нет разрешения видеть плееры — выдайте его через adb (см. инструкцию)";
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_APPLY;
        if (action == null) action = ACTION_APPLY;

        if (ACTION_DISABLE.equals(action) || !isEnabled(this)) {
            prefs(this).edit().putBoolean(KEY_ENABLED, false).apply();
            releaseAll();
            scanned.clear();
            lastStatus = "";
            sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_QUIETER.equals(action)) setLevelQuiet(level(this) - 0.03f);
        if (ACTION_LOUDER.equals(action)) setLevelQuiet(level(this) + 0.03f);

        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        if (!effects.containsKey(0)) attach(0);
        updateGain();
        bg.post(scanTask);
        getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification());
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
        return START_STICKY;
    }

    private void setLevelQuiet(float p) {
        AudioManager am = getSystemService(AudioManager.class);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        float[] st = toState(Math.max(0f, Math.min(1f, p)), max);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (int) st[0], 0);
        setAtten(this, st[1]);
    }

    private void attach(int session) {
        synchronized (effects) {
        if (effects.containsKey(session)) return;
        try {
            DynamicsProcessing.Config cfg = new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    false, 0, false, 0, false, 0, false).build();
            DynamicsProcessing dp = new DynamicsProcessing(Integer.MAX_VALUE, session, cfg);
            dp.setInputGainAllChannelsTo(-atten(this)); // сразу с нужным ослаблением
            dp.setEnabled(true);
            effects.put(session, dp);
            Log.i(TAG, "attached to session " + session);
        } catch (Throwable t) {
            Log.w(TAG, "attach failed for session " + session, t);
            if (session == 0) lastStatus = "Не удалось подключиться к общему выходу: " + t.getMessage();
        }
        }
    }

    private void detach(int session) {
        synchronized (effects) {
            DynamicsProcessing dp = effects.remove(session);
            if (dp != null) dp.release();
        }
    }

    private void updateGain() {
        float gain = -atten(this);
        synchronized (effects) {
        for (Map.Entry<Integer, DynamicsProcessing> e : effects.entrySet()) {
            try {
                e.getValue().setInputGainAllChannelsTo(gain);
                e.getValue().setEnabled(true);
            } catch (Throwable t) {
                Log.w(TAG, "gain failed for session " + e.getKey(), t);
            }
        }
        }
    }

    private void releaseAll() {
        synchronized (effects) {
            for (DynamicsProcessing dp : effects.values()) {
                try { dp.setEnabled(false); dp.release(); } catch (Throwable ignored) { }
            }
            effects.clear();
        }
    }

    private PendingIntent svc(String action, int code) {
        return PendingIntent.getService(this, code,
                new Intent(this, VolumeService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNotification() {
        float a = atten(this);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("dBTune: " + Math.round(level(this) * 100) + "%")
                .setContentText("Системный шаг " + getSystemService(AudioManager.class).getStreamVolume(AudioManager.STREAM_MUSIC)
                        + ", дополнительно " + formatDb(a))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "Тише", svc(ACTION_QUIETER, 1)).build())
                .addAction(new Notification.Action.Builder(null, "Громче", svc(ACTION_LOUDER, 2)).build())
                .addAction(new Notification.Action.Builder(null, "Отключить", svc(ACTION_DISABLE, 3)).build())
                .build();
    }

    @Override
    public void onDestroy() {
        instance = null;
        releaseAll();
        scanned.clear();
        if (sessionReceiver != null) unregisterReceiver(sessionReceiver);
        if (playbackCb != null) getSystemService(AudioManager.class).unregisterAudioPlaybackCallback(playbackCb);
        if (worker != null) worker.quitSafely();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
