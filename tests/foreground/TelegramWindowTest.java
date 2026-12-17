package com.eyecare.app;
public class TelegramWindowTest {
    static void check(boolean expected, int type, String pkg, boolean active, boolean focused,
                      int display, boolean full, boolean pip) {
        WindowLedger.Win w = new WindowLedger.Win(10349, type, 0, display, active, focused, pip,
                pkg, null, 0, 0, 1080, 2400, true, 1, 1, 1, full, false, false);
        if (w.isApp() != expected) throw new AssertionError(pkg + " type " + type);
    }
    public static void main(String[] args) {
        String p = "org.telegram.messenger.web";
        check(true, -1, p, true, true, 0, true, false);
        check(false, -1, p, false, true, 0, true, false);
        check(false, -1, p, true, false, 0, true, false);
        check(false, -1, p, true, true, 1, true, false);
        check(false, -1, p, true, true, 0, false, false);
        check(false, -1, p, true, true, 0, true, true);
        check(false, -1, "com.bbk.launcher2", true, true, 0, true, false);
        check(false, 3, "com.vivo.upslide", true, true, 0, true, false);
        check(true, 1, "other", false, false, 0, true, false);
        System.out.println("9 window cases passed");
    }
}
