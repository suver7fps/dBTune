package com.local.absvolume;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.net.Uri;
import android.provider.Settings;

/**
 * Системный ночной свет через Settings.Secure. Нужно разрешение
 * WRITE_SECURE_SETTINGS, его выдают один раз через adb:
 * adb shell pm grant com.local.absvolume android.permission.WRITE_SECURE_SETTINGS
 */
final class NightLight {
    static final String KEY_ACTIVATED = "night_display_activated";
    static final String KEY_TEMP = "night_display_color_temperature";

    private NightLight() { }

    static Uri uri(String key) { return Settings.Secure.getUriFor(key); }

    static boolean canWrite(Context c) {
        return c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private static int sysInt(String name, int fallback) {
        Resources r = Resources.getSystem();
        int id = r.getIdentifier(name, "integer", "android");
        if (id == 0) return fallback;
        try { return r.getInteger(id); } catch (Resources.NotFoundException e) { return fallback; }
    }

    /** Самая тёплая температура, которую допускает система. */
    static int minTemp() { return sysInt("config_nightDisplayColorTemperatureMin", 2596); }

    /** Самая холодная температура ночного света. */
    static int maxTemp() { return sysInt("config_nightDisplayColorTemperatureMax", 4082); }

    static boolean isOn(Context c) {
        return Settings.Secure.getInt(c.getContentResolver(), KEY_ACTIVATED, 0) == 1;
    }

    static int temp(Context c) {
        int def = sysInt("config_nightDisplayColorTemperatureDefault", 2850);
        return Settings.Secure.getInt(c.getContentResolver(), KEY_TEMP, def);
    }

    /** Теплота 0..1: 0 — самый холодный вариант, 1 — самый тёплый. */
    static float warmth(Context c) {
        int lo = minTemp(), hi = maxTemp();
        return Math.max(0f, Math.min(1f, (float) (hi - temp(c)) / (hi - lo)));
    }

    static int tempFor(float warmth) {
        int lo = minTemp(), hi = maxTemp();
        return Math.round(hi - Math.max(0f, Math.min(1f, warmth)) * (hi - lo));
    }

    static boolean setOn(Context c, boolean on) {
        try {
            return Settings.Secure.putInt(c.getContentResolver(), KEY_ACTIVATED, on ? 1 : 0);
        } catch (SecurityException e) {
            return false;
        }
    }

    static boolean setWarmth(Context c, float warmth) {
        ContentResolver cr = c.getContentResolver();
        try {
            return Settings.Secure.putInt(cr, KEY_TEMP, tempFor(warmth));
        } catch (SecurityException e) {
            return false;
        }
    }
}
