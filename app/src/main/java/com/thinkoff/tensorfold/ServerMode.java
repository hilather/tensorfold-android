package com.thinkoff.tensorfold;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.PowerManager;
import android.util.Base64;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * Server mode: off by default. When on, the TensorFold Connect API also answers other devices on the same Wi-Fi (or
 * Ethernet), with a key of its own, from a foreground service that keeps serving with the screen off. Callers from
 * the mobile network or the internet are never answered.
 */
final class ServerMode {
    private ServerMode() {}

    static final String ACTION_START = AppInfo.ACTION_SERVER_START, ACTION_STOP = AppInfo.ACTION_SERVER_STOP;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("server_mode", Context.MODE_PRIVATE);
    }

    static boolean on(Context c) { return prefs(c).getBoolean("on", false); }

    static void setOn(Context c, boolean on) {
        prefs(c).edit().putBoolean("on", on).apply();
        Intent i = new Intent(c, ConnectService.class).setAction(on ? ACTION_START : ACTION_STOP);
        if (on && Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    /** The key other devices send as Authorization: Bearer <key>; made when first asked for. */
    static synchronized String key(Context c) {
        String k = prefs(c).getString("key", null);
        if (k == null) k = newKey(c);
        return k;
    }

    static synchronized String newKey(Context c) {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        String k = "cns_" + Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        prefs(c).edit().putString("key", k).apply();
        return k;
    }

    static boolean keyMatches(Context c, String bearer) {
        String k = prefs(c).getString("key", null);
        return k != null && ConnectHttp.sameKey(k, bearer);
    }

    /** This phone's addresses on Wi-Fi and Ethernet networks (never mobile data). */
    static List<InetAddress> localNetworkAddresses(Context c) {
        List<InetAddress> out = new ArrayList<>();
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return out;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp == null) continue;
            for (LinkAddress la : lp.getLinkAddresses()) out.add(la.getAddress());
        }
        return out;
    }

    /** The address to show: http://<Wi-Fi IPv4>:8765/v1, or null when not on Wi-Fi. */
    static String baseUrl(Context c) {
        for (InetAddress a : localNetworkAddresses(c)) {
            if (a instanceof Inet4Address) return "http://" + a.getHostAddress() + ":" + ConnectServer.PORT + "/v1";
        }
        return null;
    }

    /** True when the connection came in on this phone's Wi-Fi or Ethernet address. */
    static boolean arrivedOnLocalNetwork(Context c, InetAddress local) {
        if (local == null) return false;
        for (InetAddress a : localNetworkAddresses(c)) if (a.equals(local)) return true;
        return false;
    }

    /** Android's thermal status is severe (3) or worse: stop answering until the phone cools down. */
    static boolean tooHot(Context c) {
        if (Build.VERSION.SDK_INT < 29) return false;
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE;
    }
}
