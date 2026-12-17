package com.eyecare.app;

public final class TelegramRevealTest {
    private static int count;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("case " + (count + 1));
        count++;
    }
    public static void main(String[] args) {
        TelegramReveal r = new TelegramReveal(true, 300);
        check(!r.due(389));
        check(!r.sample(390, true, true));
        check(!r.sample(469, true, true));
        check(r.sample(470, true, true));
        r = new TelegramReveal(false, 300);
        check(!r.due(500));
        check(!r.sample(600, true, true));
        r = new TelegramReveal(true, 300);
        check(!r.sample(400, true, true));
        check(!r.sample(480, false, true));
        check(!r.due(600));
        r = new TelegramReveal(true, 300);
        check(!r.sample(400, true, true));
        check(!r.sample(480, true, false));
        check(!r.sample(560, true, true));
        check(r.sample(640, true, true));
        check(!r.due(820));
        r = new TelegramReveal(true, 500);
        check(!r.due(589));
        check(r.due(590));
        System.out.println(count + " reveal checks passed");
    }
}
