package com.thinkoff.tensorfold;

/**
 * Where the start screen's Free memory button tries to go, best first. Android lets an app close only its own
 * processes, so the button sends the user to Samsung Device care's Memory screen, where "Clean now" stops
 * background apps. On the S26 (One UI, Android 17) the action below resolves to RamActivity2, but a third-party
 * app may still be refused (activity not exported, or guarded by a permission), so each step is tried in turn and
 * a refusal moves to the next one. The last steps land one or two taps away from Memory, with a hint.
 */
final class MemoryCleaner {
    private MemoryCleaner() {}

    static final String LOOL = "com.samsung.android.lool";

    /** One way to open a screen: by intent action, or by explicit component (package/class). */
    static final class Target {
        final String action;
        final String component;
        /** Shown after opening, when this screen is not the Memory screen itself; null when it is. */
        final String hint;

        Target(String action, String component, String hint) {
            this.action = action;
            this.component = component;
            this.hint = hint;
        }
    }

    static final String HINT_DEVICE_CARE = "Tap Memory, then Clean now";
    static final String HINT_SETTINGS = "Tap Device care, then Memory, then Clean now";

    static final Target[] TARGETS = {
        new Target("com.samsung.android.sm.ACTION_RAM", null, null),
        new Target(null, LOOL + "/com.samsung.android.sm.ram.ui.RamActivity2", null),
        new Target(null, LOOL + "/com.samsung.android.sm.score.ui.ScoreBoardActivity", HINT_DEVICE_CARE),
        new Target(null, LOOL + "/com.samsung.android.sm.score.ui.WidgetLauncherActivity", HINT_DEVICE_CARE),
        new Target("android.settings.SETTINGS", null, HINT_SETTINGS),
    };
}
