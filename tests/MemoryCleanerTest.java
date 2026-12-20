package com.thinkoff.tensorfold;

public final class MemoryCleanerTest {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        MemoryCleaner.Target[] t = MemoryCleaner.TARGETS;
        check(t.length >= 3, "a fallback chain, not one target");
        check("com.samsung.android.sm.ACTION_RAM".equals(t[0].action) && t[0].hint == null, "Memory screen by action first");
        check(t[1].component != null && t[1].component.endsWith(".ram.ui.RamActivity2") && t[1].hint == null, "Memory screen by component second");
        check("android.settings.SETTINGS".equals(t[t.length - 1].action) && t[t.length - 1].hint != null, "Settings last, with a hint");
        for (MemoryCleaner.Target x : t) {
            check((x.action == null) != (x.component == null), "exactly one of action or component");
            if (x.component != null) {
                int slash = x.component.indexOf('/');
                check(slash > 0 && slash == x.component.lastIndexOf('/'), "component is package/class: " + x.component);
                check(x.component.startsWith(MemoryCleaner.LOOL + "/"), "component is in Device care: " + x.component);
                check(x.component.substring(slash + 1).startsWith("com."), "class name is fully qualified: " + x.component);
            }
            check(!"android.settings.MANAGE_APPLICATIONS_SETTINGS".equals(x.action), "never the apps list");
        }
        boolean memoryDone = false;
        for (MemoryCleaner.Target x : t) {
            if (x.hint != null) memoryDone = true;
            else check(!memoryDone, "targets that open Memory directly come before the ones that need a hint");
        }
        System.out.println("MemoryCleanerTest: " + t.length + " targets in order");
    }
}
