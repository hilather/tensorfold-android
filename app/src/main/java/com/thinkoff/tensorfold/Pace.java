package com.thinkoff.tensorfold;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Section 5a: Thermal-aware decode pace cap (Off / Auto / Fixed 4..15 tok/s).
 *
 * Pure-Java {@link Controller} holds the state machine and is fully JVM-testable.
 * {@link Monitor} hooks Android's API 29+ thermal listener and API 30+ headroom polling for the duration of a reply.
 */
final class Pace {
    private Pace() {}

    static final String MODE_OFF = "off";
    static final String MODE_AUTO = "auto";
    static final String MODE_FIXED = "fixed";
    static final String DEFAULT_MODE = MODE_AUTO;

    static final int MIN_FIXED_TPS = 4;
    static final int MAX_FIXED_TPS = 15;
    static final int DEFAULT_FIXED_TPS = 8;
    static final float HEADROOM_MODERATE_THRESHOLD = 0.85f;
    static final float MIN_AUTO_CAP_TPS = 2.0f;
    static final String PAUSED_TOO_HOT = "Paused: the phone is too hot";

    enum ThermalLevel {
        NONE,
        LIGHT,
        MODERATE,
        SEVERE,
        CRITICAL;

        static ThermalLevel fromAndroidStatus(int status) {
            if (status >= PowerManager.THERMAL_STATUS_CRITICAL) return CRITICAL;
            if (status >= PowerManager.THERMAL_STATUS_SEVERE) return SEVERE;
            if (status >= PowerManager.THERMAL_STATUS_MODERATE) return MODERATE;
            if (status >= PowerManager.THERMAL_STATUS_LIGHT) return LIGHT;
            return NONE;
        }
    }

    static final class Action {
        final float targetTps;       // 0 = uncapped
        final boolean stopTooHot;    // true at CRITICAL in Auto mode

        Action(float targetTps, boolean stopTooHot) {
            this.targetTps = targetTps;
            this.stopTooHot = stopTooHot;
        }
    }

    static String normalizeMode(String m) {
        if (MODE_OFF.equals(m) || MODE_FIXED.equals(m) || MODE_AUTO.equals(m)) return m;
        return DEFAULT_MODE;
    }

    static int clampFixedTps(int tps) {
        return Math.max(MIN_FIXED_TPS, Math.min(MAX_FIXED_TPS, tps));
    }

    /**
     * Pure-Java pacing decision engine.
     *  - Off: always 0 (uncapped).
     *  - Fixed: always fixedTps (4..15).
     *  - Auto: uncapped while cool; MODERATE (or headroom >= 0.85) -> 70% of 64-tok baseline;
     *          SEVERE -> 50% of 64-tok baseline; CRITICAL -> stop reply ("Paused: the phone is too hot").
     */
    static final class Controller {
        private final String mode;
        private final int fixedTps;
        private final boolean thermalAvailable;
        private float baselineTps = 0f;
        private boolean baselineLocked = false;
        private ThermalLevel thermal = ThermalLevel.NONE;
        private float headroom = Float.NaN;

        Controller(String mode, int fixedTps, boolean thermalAvailable) {
            this.mode = normalizeMode(mode);
            this.fixedTps = clampFixedTps(fixedTps);
            this.thermalAvailable = thermalAvailable;
        }

        /** Updates the baseline rate from live stats; locks once >= 64 tokens are generated. */
        synchronized void observeStats(PerfStats.Snapshot stats) {
            if (stats == null || baselineLocked) return;
            double tps = stats.decodeTps();
            if (tps > 0.0) {
                baselineTps = (float) tps;
                if (stats.generated >= 64) {
                    baselineLocked = true;
                }
            }
        }

        synchronized float baselineTps() {
            return baselineTps;
        }

        synchronized Action updateThermal(ThermalLevel level, float headroom10s) {
            this.thermal = level == null ? ThermalLevel.NONE : level;
            this.headroom = headroom10s;
            return evaluate();
        }

        synchronized ThermalLevel effectiveLevel() {
            if (!thermalAvailable) return ThermalLevel.NONE;
            ThermalLevel eff = thermal;
            if (Float.isFinite(headroom) && headroom >= HEADROOM_MODERATE_THRESHOLD
                    && eff.ordinal() < ThermalLevel.MODERATE.ordinal()) {
                eff = ThermalLevel.MODERATE;
            }
            return eff;
        }

        synchronized Action evaluate() {
            if (MODE_OFF.equals(mode)) return new Action(0f, false);
            if (MODE_FIXED.equals(mode)) return new Action(fixedTps, false);
            // Auto mode
            if (!thermalAvailable) return new Action(0f, false);
            ThermalLevel eff = effectiveLevel();
            if (eff == ThermalLevel.CRITICAL) {
                return new Action(0f, true);
            }
            if (eff == ThermalLevel.SEVERE) {
                float base = baselineTps > 0f ? baselineTps : DEFAULT_FIXED_TPS;
                return new Action(Math.max(MIN_AUTO_CAP_TPS, base * 0.50f), false);
            }
            if (eff == ThermalLevel.MODERATE) {
                float base = baselineTps > 0f ? baselineTps : DEFAULT_FIXED_TPS;
                return new Action(Math.max(MIN_AUTO_CAP_TPS, base * 0.70f), false);
            }
            return new Action(0f, false);
        }
    }

    /** Reads battery temperature in Celsius from the sticky BATTERY_CHANGED broadcast, or null if unavailable. */
    static Float batteryTempC(Context c) {
        try {
            Intent i = c.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) return null;
            int tenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            if (tenths == Integer.MIN_VALUE || tenths < -400 || tenths > 1200) return null;
            return tenths / 10.0f;
        } catch (Exception ignored) {
            return null;
        }
    }

    static boolean isThermalAvailable(Context c) {
        if (Build.VERSION.SDK_INT < 29) return false;
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm != null;
    }

    static ThermalLevel currentThermalLevel(Context c) {
        if (Build.VERSION.SDK_INT < 29) return ThermalLevel.NONE;
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        if (pm == null) return ThermalLevel.NONE;
        try {
            return ThermalLevel.fromAndroidStatus(pm.getCurrentThermalStatus());
        } catch (Exception ignored) {
            return ThermalLevel.NONE;
        }
    }

    static float currentThermalHeadroom(Context c) {
        if (Build.VERSION.SDK_INT < 30) return Float.NaN;
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        if (pm == null) return Float.NaN;
        try {
            return pm.getThermalHeadroom(10);
        } catch (Exception ignored) {
            return Float.NaN;
        }
    }

    static String currentThermalLabel(Context c) {
        if (!isThermalAvailable(c)) return null;
        return currentThermalLevel(c).name();
    }

    /**
     * Per-reply thermal & pace monitor:
     *  - Registers PowerManager.OnThermalStatusChangedListener on API 29+
     *  - Polls getThermalHeadroom(10) every 2 s on API 30+
     *  - Calls EngineBridge.setPace() on every change, and triggers onTooHot when CRITICAL is reached in Auto mode.
     */
    static final class Monitor {
        private final Context app;
        private final Controller controller;
        private final Runnable onTooHot;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private PowerManager.OnThermalStatusChangedListener listener;
        private boolean running;
        private boolean stoppedForHeat;
        private float lastAppliedPace = -1f;

        private final Runnable headroomPoller = new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                pollNow();
                handler.postDelayed(this, 2000);
            }
        };

        Monitor(Context c, String mode, int fixedTps, Runnable onTooHot) {
            this.app = c.getApplicationContext();
            this.controller = new Controller(mode, fixedTps, isThermalAvailable(app));
            this.onTooHot = onTooHot;
        }

        synchronized void start() {
            if (running) return;
            running = true;
            stoppedForHeat = false;
            lastAppliedPace = -1f;
            if (Build.VERSION.SDK_INT >= 29) {
                PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    listener = status -> apply(controller.updateThermal(
                            ThermalLevel.fromAndroidStatus(status), currentThermalHeadroom(app)));
                    try {
                        pm.addThermalStatusListener(listener);
                    } catch (Exception ignored) {
                        listener = null;
                    }
                }
            }
            pollNow();
            handler.postDelayed(headroomPoller, 2000);
        }

        synchronized void observeStats(PerfStats.Snapshot stats) {
            if (!running) return;
            controller.observeStats(stats);
            apply(controller.evaluate());
        }

        synchronized boolean wasStoppedForHeat() {
            return stoppedForHeat;
        }

        private synchronized void pollNow() {
            if (!running) return;
            ThermalLevel lvl = currentThermalLevel(app);
            float hr = currentThermalHeadroom(app);
            apply(controller.updateThermal(lvl, hr));
        }

        private synchronized void apply(Action act) {
            if (!running) return;
            if (act.stopTooHot) {
                if (!stoppedForHeat) {
                    stoppedForHeat = true;
                    EngineBridge.setPace(0f);
                    EngineBridge.stop();
                    if (onTooHot != null) handler.post(onTooHot);
                }
                return;
            }
            if (Math.abs(act.targetTps - lastAppliedPace) > 0.05f) {
                lastAppliedPace = act.targetTps;
                EngineBridge.setPace(act.targetTps);
            }
        }

        synchronized void stop() {
            running = false;
            handler.removeCallbacks(headroomPoller);
            if (Build.VERSION.SDK_INT >= 29 && listener != null) {
                PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    try { pm.removeThermalStatusListener(listener); } catch (Exception ignored) {}
                }
                listener = null;
            }
            EngineBridge.setPace(0f);
        }
    }
}
