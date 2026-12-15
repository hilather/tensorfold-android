package com.thinkoff.tensorfold;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Which apps may use TensorFold Connect: one random key per app package, kept in this app's private storage (no
 * backup: allowBackup is false). Settings > Connected apps lists and removes them.
 */
final class ConnectGrants {
    private ConnectGrants() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("connect_grants", Context.MODE_PRIVATE);
    }

    /** The app's key, made on its first Allow. */
    static synchronized String grant(Context c, String pkg) {
        String key = prefs(c).getString(pkg, null);
        if (key != null) return key;
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        key = "cnc_" + Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        prefs(c).edit().putString(pkg, key).apply();
        return key;
    }

    /** The package a key belongs to, or null. */
    static String packageFor(Context c, String key) {
        if (key == null) return null;
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
            if (e.getValue() instanceof String && ConnectHttp.sameKey((String) e.getValue(), key)) return e.getKey();
        }
        return null;
    }

    static List<String> packages(Context c) {
        List<String> out = new ArrayList<>(prefs(c).getAll().keySet());
        java.util.Collections.sort(out);
        return out;
    }

    static void revoke(Context c, String pkg) {
        prefs(c).edit().remove(pkg).apply();
    }

    /** The app's name as Android reports it, or its package name. */
    static String label(Context c, String pkg) {
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }
}
