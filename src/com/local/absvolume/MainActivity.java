package com.local.absvolume;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {
    private AudioManager audio;
    private TextView deviceText, modeStatus, effectStatus, volumeHint;
    private Button btnOn, btnOff;
    private final java.util.List<ThickSlider> sliders = new java.util.ArrayList<>();
    private float current;
    private TextView nlStatus, nlHint;
    private Button nlOn, nlOff;
    private ThickSlider nlSlider;
    private static final int AMBER = 0xFFEF9F27;
    private final android.database.ContentObserver nlObserver =
            new android.database.ContentObserver(new android.os.Handler(android.os.Looper.getMainLooper())) {
                @Override public void onChange(boolean self) { refreshNight(); }
            };
    private boolean dark;
    private int fg, fgDim, cardBg, accent, trackColor;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            refresh();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        audio = getSystemService(AudioManager.class);
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        fg = dark ? 0xFFECECF1 : 0xFF1B1B1F;
        fgDim = dark ? 0xFFA6A6B0 : 0xFF5E5E66;
        cardBg = dark ? 0xFF24242B : 0xFFF1F1F6;
        trackColor = dark ? 0xFF3A3A44 : 0xFFDCDCE6;
        accent = 0xFF3D5AFE;

        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        if (getActionBar() != null) getActionBar().hide();
        setContentView(buildUi());
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(20), dp(18), dp(20));

        TextView title = text("dBTune", 24, fg);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        deviceText = text("", 13, fgDim);
        deviceText.setPadding(0, dp(2), 0, dp(12));
        root.addView(deviceText);

        // --- Ночной свет ---
        LinearLayout nl = card();
        LinearLayout head = new LinearLayout(this);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView nlTitle = header("Ночной свет");
        head.addView(nlTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        nlStatus = text("", 12, fgDim);
        head.addView(nlStatus);
        nl.addView(head);
        nlHint = text("", 12, 0xFFFAC775);
        nlHint.setVisibility(View.GONE);
        nl.addView(nlHint);
        LinearLayout nlRow = new LinearLayout(this);
        nlRow.setPadding(0, dp(8), 0, 0);
        nlOn = button("Включить", true);
        nlOff = button("Отключить", false);
        nlOn.setOnClickListener(v -> { NightLight.setOn(this, true); refreshNight(); });
        nlOff.setOnClickListener(v -> { NightLight.setOn(this, false); refreshNight(); });
        nlRow.addView(nlOn, weight());
        nlRow.addView(new View(this), new LinearLayout.LayoutParams(dp(12), 1));
        nlRow.addView(nlOff, weight());
        nl.addView(nlRow);
        nlSlider = new ThickSlider(this, trackColor, AMBER, Color.WHITE);
        nlSlider.setHeightDp(48);
        nlSlider.setMoonIcon(true);
        nlSlider.setListener((v, user) -> {
            if (!user) return;
            NightLight.setWarmth(this, v);
            updateNightLabels(v);
        });
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(8);
        nl.addView(nlSlider, nlp);
        root.addView(nl);

        // --- Режим (сверху) ---
        LinearLayout mode = card();
        mode.addView(header("Отключить абсолютный уровень громкости"));
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(10), 0, 0);
        btnOn = button("Включить", true);
        btnOff = button("Отключить", false);
        btnOn.setOnClickListener(v -> { VolumeService.setEnabled(this, true); refreshSoon(); });
        btnOff.setOnClickListener(v -> { VolumeService.setEnabled(this, false); refreshSoon(); });
        row.addView(btnOn, weight());
        row.addView(new View(this), new LinearLayout.LayoutParams(dp(12), 1));
        row.addView(btnOff, weight());
        mode.addView(row);
        modeStatus = text("", 13, fg);
        modeStatus.setPadding(0, dp(10), 0, 0);
        mode.addView(modeStatus);
        effectStatus = text("", 12, fgDim);
        mode.addView(effectStatus);
        root.addView(mode);

        // --- Громкость: все шкалы ---
        LinearLayout vol = card();
        vol.addView(header("Громкость"));
        volumeHint = text("", 12, fgDim);
        volumeHint.setPadding(0, dp(2), 0, 0);
        vol.addView(volumeHint);

        addVariant(vol, "Линейная", "равномерный ход", ThickSlider.LINEAR, false);
        addVariant(vol, "Логарифмическая", "тихая часть шире", Curves.log(0.7f), false);
        addVariant(vol, "Фокус 20–30%", "половина хода на 20–30%",
                Curves.piecewise(new float[]{0f, 0.25f, 0.75f, 1f}, new float[]{0f, 0.20f, 0.30f, 1f}), false);
        addVariant(vol, "Лупа", "плавно растянуто около 25%", Curves.lens(0.25f, 0.06f, 5f), false);
        addVariant(vol, "Точная", "ведите палец ниже — медленнее", ThickSlider.LINEAR, true);
        root.addView(vol);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(dark ? 0xFF121216 : Color.WHITE);
        sv.addView(root);
        sv.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets bars = ins.getInsets(android.view.WindowInsets.Type.systemBars());
            root.setPadding(dp(18), bars.top + dp(12), dp(18), bars.bottom + dp(16));
            return ins;
        });
        return sv;
    }

    private void addVariant(LinearLayout parent, String name, String desc, ThickSlider.Curve curve, boolean scrub) {
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(name);
        sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, name.length(), 0);
        int dStart = sb.length();
        sb.append("  ").append(desc);
        sb.setSpan(new android.text.style.ForegroundColorSpan(fgDim), dStart, sb.length(), 0);
        TextView n = text("", 14, fg);
        n.setText(sb);
        n.setSingleLine(true);
        n.setPadding(dp(4), dp(12), 0, dp(6));
        parent.addView(n);
        ThickSlider sl = new ThickSlider(this, trackColor, accent, Color.WHITE);
        sl.setHeightDp(54);
        sl.setCurve(curve);
        sl.setScrub(scrub);
        sl.setListener((v, user) -> {
            if (!user) return;
            current = v;
            if (VolumeService.isEnabled(this)) {
                VolumeService.setLevel(this, v);
            } else {
                int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int st = Math.round(v * max);
                if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != st) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, st, 0);
                }
            }
            for (ThickSlider o : sliders) if (o != sl) o.setValue(v);
            updateLabels();
        });
        parent.addView(sl, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        sliders.add(sl);
    }

    private void refreshNight() {
        boolean can = NightLight.canWrite(this);
        boolean on = NightLight.isOn(this);
        styleButton(nlOn, !on);
        styleButton(nlOff, on);
        nlOn.setEnabled(can && !on);
        nlOff.setEnabled(can && on);
        nlSlider.setEnabled(can);
        nlSlider.setColors(trackColor, on ? AMBER : 0xFF5E5E5E);
        nlHint.setVisibility(can ? View.GONE : View.VISIBLE);
        nlHint.setText("Нужно разрешение: adb shell pm grant com.local.absvolume "
                + "android.permission.WRITE_SECURE_SETTINGS");
        float w = NightLight.warmth(this);
        nlSlider.setValue(w);
        updateNightLabels(w);
    }

    private void updateNightLabels(float w) {
        boolean on = NightLight.isOn(this);
        nlSlider.setText("Теплота " + Math.round(w * 100) + "%");
        nlStatus.setText((on ? "Включён · " : "Выключен · ") + NightLight.tempFor(w) + " K");
    }

    private void refreshSoon() {
        refresh();
        getWindow().getDecorView().postDelayed(this::refresh, 400);
    }

    private void refresh() {
        boolean on = VolumeService.isEnabled(this);
        btnOn.setEnabled(!on);
        btnOff.setEnabled(on);
        styleButton(btnOn, !on);
        styleButton(btnOff, on);
        modeStatus.setText(on ? "Включено: телефон приглушает сам, громкость плавная и тише минимума"
                : "Выключено: обычные шаги системы");
        effectStatus.setText(on ? VolumeService.lastStatus : "");
        deviceText.setText("Выход: " + currentDevice());
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        current = on ? VolumeService.level(this) : (float) cur / max;
        for (ThickSlider sl : sliders) sl.setValue(current);
        updateLabels();
    }

    private void updateLabels() {
        boolean on = VolumeService.isEnabled(this);
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        String t = String.format(java.util.Locale.US, "%.1f%%", current * 100);
        for (ThickSlider sl : sliders) sl.setText(t);
        if (on) {
            float a = VolumeService.atten(this);
            volumeHint.setText("Системный шаг " + cur + " из " + max
                    + (a > 0.05f ? ", дополнительно " + VolumeService.formatDb(a) : ""));
        } else {
            volumeHint.setText("Шаг " + cur + " из " + max + " · для плавной регулировки включите режим");
        }
    }

    private String currentDevice() {
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLE_HEADSET
                    || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                return d.getProductName() + (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ? " (Bluetooth)" : "");
            }
        }
        return "динамик телефона";
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        f.addAction(VolumeService.ACTION_STATE_CHANGED);
        f.addAction(AudioManager.ACTION_HEADSET_PLUG);
        registerReceiver(receiver, f, RECEIVER_EXPORTED);
        VolumeService.apply(this); // восстановить эффект, если режим включён
        getContentResolver().registerContentObserver(NightLight.uri(NightLight.KEY_ACTIVATED), false, nlObserver);
        getContentResolver().registerContentObserver(NightLight.uri(NightLight.KEY_TEMP), false, nlObserver);
        refresh();
        refreshNight();
    }

    @Override
    protected void onPause() {
        unregisterReceiver(receiver);
        getContentResolver().unregisterContentObserver(nlObserver);
        super.onPause();
    }

    // ---------- UI helpers ----------
    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView header(String s) {
        TextView t = text(s, 17, fg);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cardBg);
        bg.setCornerRadius(dp(22));
        c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        c.setLayoutParams(lp);
        return c;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(16);
        styleButton(b, primary);
        return b;
    }

    private void styleButton(Button b, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24));
        if (active) {
            bg.setColor(accent);
            b.setTextColor(Color.WHITE);
        } else {
            bg.setColor(dark ? 0xFF33333B : 0xFFDCDCE4);
            b.setTextColor(fgDim);
        }
        b.setBackground(bg);
        b.setStateListAnimator(null);
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, dp(48), 1f);
    }
}
