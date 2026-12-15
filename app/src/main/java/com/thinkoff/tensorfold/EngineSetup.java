package com.thinkoff.tensorfold;

import android.content.Context;
import android.content.SharedPreferences;
import android.system.Os;

import java.io.File;
import java.util.Locale;

/**
 * The engine's switches, set from the app's settings before a generation. Shared by the chat (ChatActivity) and
 * connected apps (ConnectServer), which can run in a process where the chat screen was never opened.
 */
final class EngineSetup {
    private EngineSetup() {}

    static final String EFFORT_OFF = "off";
    static final String EFFORT_LOW = "low";
    static final String EFFORT_HIGH = "high";
    static final String EFFORT_XHIGH = "xhigh";

    static final String PREF_DEFAULT_EFFORT = "default_reasoning_effort";
    static final String PREF_DRY_ENABLED = "dry_enabled";
    static final String PREF_DRY_MULT = "dry_multiplier";
    static final String PREF_DRY_ALLOWED = "dry_allowed_length";

    static final double DEFAULT_DRY_MULT = 0.70;
    static final double DRY_BASE = 1.75;
    static final int DEFAULT_DRY_ALLOWED = 8;
    static final int DRY_LAST_N = 1024;
    static final double MIN_DRY_MULT = 0.0, MAX_DRY_MULT = 2.0;
    static final int MIN_DRY_ALLOWED = 2, MAX_DRY_ALLOWED = 64;

    private static final String FALLBACK_MODEL_FOLDER = "Qwen4-35B-A3B-Heretic-NVFP4";
    private static volatile String cachedModelFolder;

    /** The chat screen's preferences (Activity.getPreferences uses the activity's class name). */
    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ChatActivity", Context.MODE_PRIVATE);
    }

    static boolean fastModeOn(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.getBoolean("fast_default_1212", false)) {
            p.edit().putBoolean("fast_mode_q2", true).putBoolean("fast_default_1212", true).apply();
            return true;
        }
        return p.getBoolean("fast_mode_q2", true);
    }

    /** True when this install passed the chat's GPU check (or the user chose Try anyway in the chat). */
    static boolean gpuChecked(Context c) {
        long installed = 0;
        try {
            installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (Exception ignored) {
            // Same fallback as the chat's own key.
        }
        SharedPreferences p = prefs(c);
        return "ok".equals(p.getString("gpu_check@" + installed, null)) || p.getBoolean("gpu_check_override", false);
    }

    static String modelFolder(Context c) {
        String f = cachedModelFolder;
        if (f != null) return f;
        try {
            f = ModelDownloader.loadManifest(c).folder;
        } catch (Exception ignored) {
            f = FALLBACK_MODEL_FOLDER;
        }
        cachedModelFolder = f;
        return f;
    }

    static File modelDir(Context c) {
        File ext = c.getExternalFilesDir(null);
        return ext == null ? null : new File(ext, modelFolder(c));
    }

    static String modelPath(Context c) {
        File dir = modelDir(c);
        return dir == null ? null : dir.getAbsolutePath();
    }

    static boolean isValidEffort(String effort) {
        return EFFORT_OFF.equals(effort) || EFFORT_LOW.equals(effort)
                || EFFORT_HIGH.equals(effort) || EFFORT_XHIGH.equals(effort);
    }

    static String normalizeEffort(String effort) {
        if (effort == null) return EFFORT_OFF;
        String e = effort.trim().toLowerCase(Locale.ROOT);
        return isValidEffort(e) ? e : EFFORT_OFF;
    }

    static String defaultReasoningEffort(Context c) {
        return normalizeEffort(prefs(c).getString(PREF_DEFAULT_EFFORT, EFFORT_OFF));
    }

    static boolean dryEnabled(Context c) {
        return prefs(c).getBoolean(PREF_DRY_ENABLED, false);
    }

    static double dryMultiplier(Context c) {
        return clampDryMultiplier(prefs(c).getFloat(PREF_DRY_MULT, (float) DEFAULT_DRY_MULT));
    }

    static int dryAllowedLength(Context c) {
        return clampDryAllowedLength(prefs(c).getInt(PREF_DRY_ALLOWED, DEFAULT_DRY_ALLOWED));
    }

    static double clampDryMultiplier(double v) {
        if (!Double.isFinite(v)) return DEFAULT_DRY_MULT;
        return Math.max(MIN_DRY_MULT, Math.min(MAX_DRY_MULT, v));
    }

    static int clampDryAllowedLength(int v) {
        return Math.max(MIN_DRY_ALLOWED, Math.min(MAX_DRY_ALLOWED, v));
    }

    /** Free storage the packed experts file needs before it is built: its 10.4 GB and room left for the phone. */
    static final long PACK_FREE_BYTES = 12L * 1024 * 1024 * 1024;

    static boolean packOn(Context c) {
        SharedPreferences p = prefs(c);
        if (p.contains("q2_pack")) return p.getBoolean("q2_pack", false);
        String dir = modelPath(c);
        if (dir == null) return false;
        if (new File(dir, "experts_q2.bin").exists()) return true;
        return new File(dir).getUsableSpace() >= PACK_FREE_BYTES;
    }

    static final int MAX_CTX = 4096, MAX_REPLY = 2048;
    /** Default prompt cap when web tools aren't configured for larger page excerpts. */
    private static final int PROMPT_CAP = 1792;

    /** Prompt tokens that fit next to a reply of this length; 64 are kept spare for the chat template. */
    static int promptBudget(int replyTokens) {
        return Math.min(PROMPT_CAP, MAX_CTX - replyTokens) - 64;
    }

    /**
     * Prompt token budget taking into account a user-configured web fetch char limit.
     * When webMaxChars > 4000, opens the prompt cap up to the engine's actual available context
     * (MAX_CTX - max(256, replyTokens) - 64) so larger fetched pages fit instead of being truncated.
     */
    static int promptBudget(int replyTokens, int webMaxChars) {
        int base = promptBudget(replyTokens);
        if (webMaxChars <= 4000) return base;
        int neededCap = Math.min(MAX_CTX - 256, Math.max(PROMPT_CAP, (webMaxChars / 3) + 768));
        return Math.min(neededCap, MAX_CTX - replyTokens) - 64;
    }

    static void apply(Context c, boolean fastMode, int maxTokens) {
        apply(c, fastMode, maxTokens, defaultReasoningEffort(c), null, null);
    }

    static void apply(Context c, boolean fastMode, int maxTokens, String reasoningEffort,
                      Double dryMultiplierOverride, Integer dryAllowedOverride) {
        boolean npu = fastMode;
        try {
            Os.setenv("TF_VK_MAX_CTX", String.valueOf(MAX_CTX), true);
            Os.setenv("TF_VK_CHAT_MAX_TOKENS", String.valueOf(maxTokens), true);
            Os.setenv("TF_VK_EXP_Q2", fastMode ? "1" : "0", true);
            Os.setenv("TF_VK_HMX_PREFILL", npu ? "1" : "0", true);
            Os.setenv("TF_VK_PREFILL_CHUNK", npu ? "1024" : "0", true);
            Os.setenv("TF_VK_PREFILL_MOE_MB", fastMode ? "1" : "0", true);
            Os.setenv("TF_VK_PREFILL_MB", fastMode ? "1" : "0", true);
            if (fastMode && packOn(c)) Os.setenv("TF_VK_Q2_PACK", "1", true);
            else Os.unsetenv("TF_VK_Q2_PACK");
            int cacheMb = prefs(c).getInt("expert_cache_mb", 0);
            if (cacheMb >= 256) Os.setenv("TF_VK_CACHE_MB", String.valueOf(cacheMb), true);
            else Os.unsetenv("TF_VK_CACHE_MB");

            String eff = normalizeEffort(reasoningEffort);
            Os.setenv("TF_VK_REASONING_EFFORT", eff, true);

            double dryMult;
            int dryAllowed;
            if (dryMultiplierOverride != null) {
                dryMult = clampDryMultiplier(dryMultiplierOverride);
                dryAllowed = dryAllowedOverride != null ? clampDryAllowedLength(dryAllowedOverride) : DEFAULT_DRY_ALLOWED;
            } else if (dryEnabled(c)) {
                dryMult = dryMultiplier(c);
                dryAllowed = dryAllowedOverride != null ? clampDryAllowedLength(dryAllowedOverride) : dryAllowedLength(c);
            } else {
                dryMult = 0.0;
                dryAllowed = DEFAULT_DRY_ALLOWED;
            }

            if (dryMult > 0.0) {
                Os.setenv("TF_VK_DRY_MULT", String.format(Locale.US, "%.4f", dryMult), true);
                Os.setenv("TF_VK_DRY_BASE", String.format(Locale.US, "%.4f", DRY_BASE), true);
                Os.setenv("TF_VK_DRY_ALLOWED", String.valueOf(dryAllowed), true);
                Os.setenv("TF_VK_DRY_LAST_N", String.valueOf(DRY_LAST_N), true);
            } else {
                Os.unsetenv("TF_VK_DRY_MULT");
                Os.unsetenv("TF_VK_DRY_BASE");
                Os.unsetenv("TF_VK_DRY_ALLOWED");
                Os.unsetenv("TF_VK_DRY_LAST_N");
            }

            Os.setenv("ADSP_LIBRARY_PATH", c.getApplicationInfo().nativeLibraryDir
                    + ";/vendor/lib/rfsa/dsp/sdk;/vendor/lib/rfsa/adsp", true);
        } catch (Exception ignored) {
            // A switch that cannot be set leaves the engine's default.
        }
    }
}
