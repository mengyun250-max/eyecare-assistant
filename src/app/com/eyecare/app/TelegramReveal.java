package com.eyecare.app;

/** A failed read cannot prove controls were hidden. Times are since gesture completion. */
final class TelegramReveal {
    static final long FALLBACK_MS = 820;
    private long next;
    private long visibleAt = -1;
    private boolean enabled;

    TelegramReveal(boolean initiallyHidden, int doubleTapTimeout) {
        enabled = initiallyHidden;
        next = Math.max(390L, doubleTapTimeout + 90L);
    }

    boolean due(long elapsed) {
        return enabled && elapsed >= next && elapsed < FALLBACK_MS;
    }

    boolean sample(long elapsed, boolean valid, boolean visible) {
        if (!due(elapsed)) return false;
        if (!valid) {
            enabled = false;
            return false;
        }
        next = elapsed + 80;
        if (!visible) visibleAt = -1;
        else if (visibleAt < 0) visibleAt = elapsed;
        else if (elapsed - visibleAt >= 80) return true;
        return false;
    }
}
