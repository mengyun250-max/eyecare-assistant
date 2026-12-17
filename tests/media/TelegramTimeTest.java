package com.eyecare.app;

public final class TelegramTimeTest {
    private static TelegramTime time(String s) { return TelegramTime.parse(s); }
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        TelegramTime a = time("0 minutes 59 seconds of 2 minutes 12 seconds");
        TelegramTime b = time("1 分 0 秒 / 2 分 12 秒");
        check(a.advanced(b));
        check(b.unchanged(time("٠١:٠٠ / ٠٢:١٢")));
        check(!a.advanced(a));
        check(!b.advanced(a));
        check(!a.advanced(time("01:01 / 02:13")));
        check(!a.advanced(time("01:10 / 02:12")));
        check(!time("00:08 / 00:11").advanced(time("00:09 / 00:11")));
        check(!a.unchanged(b));
        check(!a.unchanged(time("0:59 / 2:13")));
        check(!a.unchanged(null));
        check(time("0:59") == null && time(null) == null);
        check(time("0:60 / 2:10") == null && time("0:00 / 0:00") == null);
        check(time("1:23:30 / 2:23:30") == null);
        check(time("99999999999999:01 / 02:03") == null);
        TelegramTime initial = time("23 分钟 37 秒 中的 5 分钟 35 秒");
        TelegramTime paused = time("23 分钟 37 秒 中的 5 分钟 36 秒");
        TelegramTime resumed = time("23 分钟 37 秒 中的 5 分钟 37 秒");
        check(initial.duration == 1417 && initial.position == 335);
        check(initial.mixedReady(paused, true, true));
        check(!initial.mixedReady(initial, true, true));
        check(!initial.mixedReady(paused, false, true));
        check(!initial.mixedReady(paused, true, false));
        check(!initial.mixedReady(null, true, true));
        check(!initial.mixedReady(time("23:38 中的 5:36"), true, true));
        check(!initial.mixedReady(time("23:37 中的 5:45"), true, true));
        check(initial.advanced(paused) && paused.advanced(resumed));
        check(initial.plausibleStop(paused) && initial.plausibleStop(initial));
        check(!initial.plausibleStop(null) && !paused.plausibleStop(initial));
        check(!initial.plausibleStop(time("23:38 中的 5:36")));
        check(!initial.plausibleStop(time("23:37 中的 5:45")));
        check(paused.unchanged(time("05:36 / 23:37")));
        check(!paused.unchanged(resumed));
        check(time("23:37 / 05:36") == null);
        check(time("23:37 中的 23:37") == null);
        check(time("05:36 中的 23:37") == null);
        check(TelegramTime.describe("23分37秒中的2分55秒").contains("reason=ok"));
        check(TelegramTime.describe("0分0秒 / 0分0秒").contains("reason=equal"));
        check(TelegramTime.describe("1:60/2:45").contains("reason=seconds"));
        check(TelegramTime.describe("2:05").contains("groups=2 reason=groups"));
        check(TelegramTime.describe("02:55 / 23:37").contains("time=[02:55 / 23:37]"));
        check(TelegramTime.describe("2 minutes 55 seconds of 23 minutes 37 seconds").contains("reason=ok"));
        check(!TelegramTime.describe("Alice\n私人消息").contains("Alice"));
        check(!TelegramTime.describe("Alice\n私人消息").contains("\n"));
        check(TelegramTime.describe("1234567890123").equals("redacted"));
        check(TelegramTime.describe("0:00\u200e/2:33").contains("\\u200e"));
        check(TelegramTime.describe(null).equals("null"));
        System.out.println("TelegramTimeTest passed");
    }
}
