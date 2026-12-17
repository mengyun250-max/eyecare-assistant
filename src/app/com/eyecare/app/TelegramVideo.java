package com.eyecare.app;

import android.content.Context;
import android.graphics.Rect;
import android.os.Handler;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Telegram PhotoViewer has no media session. Gestures must precede the overlay. */
final class TelegramVideo {
    private static final Executor IO = Executors.newSingleThreadExecutor();
    private static final String TAG = MediaGuard.TAG;
    private final Context app;
    private final String pkg;
    private final long start = System.currentTimeMillis();
    private final Rect bounds = new Rect();
    private AccessibilityNodeInfo seek;
    private AccessibilityNodeInfo viewerBar;
    private TelegramTime held, viewerStart;
    private boolean viewerMode, viewerPaused;
    private Runnable requestShow;
    private volatile boolean viewerDispatched;
    private long lastTap;
    private int window;
    private long since = start;
    private volatile boolean cancelled;

    static boolean supports(String pkg) {
        return "org.telegram.messenger".equals(pkg) || "org.telegram.messenger.web".equals(pkg);
    }

    private final boolean mixed;
    private final java.util.concurrent.CountDownLatch gestureDone = new java.util.concurrent.CountDownLatch(1);

    void cancelPreparation() { cancelled = true; }

    // MediaGuard's worker waits only until the Telegram gesture, never on the UI thread.
    void awaitGesture() {
        try {
            gestureDone.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    TelegramVideo(Context c, String pkg, boolean mixed) {
        this.mixed = mixed;
        app = c.getApplicationContext();
        this.pkg = pkg;
    }

    void prepare(Handler main, Runnable show) {
        IO.execute(() -> {
            requestShow = () -> main.post(() -> {
                if (cancelled) return;
                Dbg.i(TAG, "TG overlay request afterTapMs=" + (lastTap == 0 ? -1 :
                        SystemClock.elapsedRealtime() - lastTap));
                show.run();
            });
            try {
                pause();
            } catch (RuntimeException e) {
                Dbg.w(TAG, "TG pause " + e);
            } finally {
                showOnce();
            }
        });
    }

    // Only called on the serial IO executor. Ownership is confirmed separately.
    private void showOnce() {
        Runnable callback = requestShow;
        requestShow = null;
        if (callback != null) callback.run();
    }

    boolean handlesMedia() { return mixed || viewerDispatched || held != null || viewerPaused; }

    void finish() {
        final long closedAt = SystemClock.elapsedRealtime();
        cancelled = true;
        IO.execute(() -> {
            try {
                if (held == null && !viewerPaused) return;
                // Never issue a delayed resume if a stale window is still in the way.
                long deadline = SystemClock.uptimeMillis() + 500;
                while (!canResume() && SystemClock.uptimeMillis() < deadline
                        && !UserInput.anySince(since, app.getPackageName())) {
                    SystemClock.sleep(16);
                }
                if (!A11yService.waitOwnWindowGone(app.getPackageName(), 500)
                        || !MediaGuard.telegramOnly(app) || MediaGuard.musicActive(app)
                        || !canResume()) {
                    Dbg.i(TAG, "TG resume skipped: window, position or audio changed");
                    return;
                }
                boolean sent = tap(true, false);
                gestureDone.countDown();
                Dbg.i(TAG, "TG resume gesture=" + sent + " afterCloseMs="
                        + (SystemClock.elapsedRealtime() - closedAt));
                SystemClock.sleep(700);
                if (sent && sameWindow()) {
                    sampleTime("resumed", true);
                    if (held != null) {
                        TelegramTime after = timeOf(viewerMode ? viewerBar : seek);
                        Dbg.i(TAG, "TG resume progress=" + (after != null && after.duration == held.duration
                                && after.position > held.position ? "advanced" : "unconfirmed"));
                    }
                }
                Dbg.i(TAG, "TG resume sent=" + sent + " audio=" + MediaGuard.musicActive(app));
            } catch (RuntimeException e) {
                Dbg.w(TAG, "TG resume " + e);
            } finally {
                gestureDone.countDown();
                held = null;
                viewerPaused = false;
                if (seek != null) seek.recycle();
                seek = null;
                if (viewerBar != null) viewerBar.recycle();
                viewerBar = null;
            }
        });
    }

    private void pause() {
        boolean audio = MediaGuard.musicActive(app);
        boolean allowed = MediaGuard.telegramOnly(app);
        Dbg.i(TAG, "TG start pkg=" + pkg + " audio=" + audio + " allowed=" + allowed);
        if (cancelled || !audio || !MediaGuard.gestureSafe(app) || (!mixed && !allowed)) return;
        if (mixed) Dbg.i(TAG, "TG mixed: waiting for session pause and video progress");
        AccessibilityNodeInfo root = A11yService.focusedRoot(pkg);
        if (root == null) { Dbg.i(TAG, "TG skip: no focused root"); return; }
        boolean unique;
        try {
            window = root.getWindowId();
            root.getBoundsInScreen(bounds);
            if (bounds.isEmpty() || !scan(root, 0) || bars != 1) {
                Dbg.i(TAG, "TG skip: incomplete or ambiguous scan bars=" + bars);
                return;
            }
            unique = seek != null;
        } finally {
            root.recycle();
        }
        if (!unique) {
            Dbg.i(TAG, "TG viewer scan nodes=" + (180-remaining) + " bars=" + bars + " parsed=" + parsed);
            if (viewerBar != null) pauseViewer();
            return;
        }
        sampleTime("initial", false);
        TelegramTime before = read();
        if (before == null) { Dbg.i(TAG, "TG skip: initial refresh failed"); return; }
        Dbg.i(TAG, "TG seek found visible=" + seek.isVisibleToUser());
        SystemClock.sleep(1100);
        TelegramTime moving = read();
        if (!before.advanced(moving) || !MediaGuard.telegramOnly(app)
                || !MediaGuard.musicActive(app)) {
            Dbg.i(TAG, "TG skip: no confirmed playback");
            return;
        }
        // Only reveal controls after proving playback, even for hidden bars.
        boolean hidden = !seek.isVisibleToUser();
        if (hidden) {
            if (!tap(false, true)) return;
            SystemClock.sleep(480);
            TelegramTime visible = read();
            if (visible == null || !seek.isVisibleToUser() || !MediaGuard.musicActive(app)
                    || !(moving.unchanged(visible) || moving.advanced(visible))) return;
            moving = visible;
        }
        if (!tap(false, false)) return;
        SystemClock.sleep(550);
        TelegramTime stopped = read();
        // Some versions keep the seek bar visible while the centre button is
        // hidden. Only retry if the clock advances AFTER the first tap settled.
        if (!hidden && stopped != null && moving.duration == stopped.duration
                && MediaGuard.musicActive(app)) {
            SystemClock.sleep(1050);
            TelegramTime stillMoving = read();
            if (!stopped.advanced(stillMoving) || !seek.isVisibleToUser()
                    || !MediaGuard.telegramOnly(app) || !MediaGuard.musicActive(app)
                    || !tap(false, false)) return;
            moving = stillMoving;
            SystemClock.sleep(550);
            stopped = read();
        }
        if (stopped != null && moving.duration == stopped.duration
                && stopped.position >= moving.position && stopped.position <= moving.position + 1
                && !MediaGuard.musicActive(app)) {
            held = stopped;
            since = System.currentTimeMillis();
            Dbg.i(TAG, "TG pause confirmed");
        } else {
            Dbg.i(TAG, "TG pause unconfirmed, no resume");
        }
    }

    private boolean canResume() {
        if (!viewerMode) return held != null && held.unchanged(read());
        return viewerPaused && sameWindow()
                && (viewerStart == null || (held != null && validBar() && held.unchanged(timeOf(viewerBar))));
    }

    // The first tap may only reveal the controls. Never toggle again after silence.
    private void pauseViewer() {
        int verified = A11yService.telegramViewer(pkg, bounds);
        if (verified < 0 || verified != window) {
            Dbg.i(TAG, "TG skip: no verified full-screen viewer");
            return;
        }
        viewerMode = true;
        Dbg.i(TAG, "TG viewer win=" + window + " bounds=" + bounds);
        sampleTime("initial", false);
        boolean barValid = validBar();
        if (!barValid) {
            Dbg.i(TAG, "TG skip: stale or misplaced seek bar");
            return;
        }
        sampleTime("refreshed", false);
        if (viewerStart != null) {
            TelegramTime fresh = timeOf(viewerBar);
            if (fresh == null || fresh.duration != viewerStart.duration || fresh.duration - fresh.position < 3) {
                Dbg.i(TAG, "TG skip: invalid timeline or near end");
                return;
            }
            viewerStart = fresh;
            if (mixed) {
                // Music alone can make isMusicActive true. Require an advancing
                // Telegram clock AND settled sessions before touching the viewer.
                long deadline = SystemClock.elapsedRealtime() + 1450;
                boolean ready = false;
                while (!cancelled && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(80);
                    if (!sameWindow() || !validBar()) break;
                    TelegramTime next = timeOf(viewerBar);
                    if (!viewerStart.plausibleStop(next)) break;
                    boolean audible = MediaGuard.musicActive(app);
                    if (!audible) break;
                    if (viewerStart.mixedReady(next, MediaGuard.telegramOnly(app), audible)) {
                        viewerStart = next;
                        ready = true;
                        break;
                    }
                }
                Dbg.i(TAG, "TG mixed video ready=" + ready);
                if (!ready) return;
            }
        }
        if (mixed && viewerStart == null) return;
        boolean hidden = !viewerBar.isVisibleToUser();
        TelegramReveal reveal = new TelegramReveal(hidden, android.view.ViewConfiguration.getDoubleTapTimeout());
        Dbg.i(TAG, "TG controls hiddenInitially=" + hidden);
        for (int i = 1; i <= 2; i++) {
            if (i == 2 && viewerStart != null
                    && (!validBar() || !viewerStart.plausibleStop(timeOf(viewerBar)))) {
                Dbg.i(TAG, "TG skip second tap: timeline changed");
                return;
            }
            if (cancelled || !MediaGuard.telegramOnly(app) || !MediaGuard.musicActive(app)
                    || !sameWindow() || !tap(false, false)) return;
            lastTap = SystemClock.elapsedRealtime();
            // A second tap is final. Let Telegram resolve its single tap while
            // the overlay is being drawn. Keep observing audio on this worker.
            long limit = i == 1 ? TelegramReveal.FALLBACK_MS : 1100L;
            boolean quiet = false;
            while (SystemClock.elapsedRealtime() - lastTap < limit) {
                if (!MediaGuard.musicActive(app)) {
                    quiet = true;
                    break;
                }
                long elapsed = SystemClock.elapsedRealtime() - lastTap;
                if (i == 1 && reveal.due(elapsed)) {
                    boolean valid = validBar();
                    boolean visible = valid && viewerBar.isVisibleToUser();
                    boolean ready = reveal.sample(SystemClock.elapsedRealtime() - lastTap, valid, visible);
                    Dbg.i(TAG, "TG reveal elapsed=" + elapsed + " valid=" + valid
                            + " visible=" + visible + " ready=" + ready);
                    if (ready) sampleTime("revealed", false);
                    if (ready) break; // The next iteration rechecks audio, session, input and window.
                }
                if (i == 2 && !viewerDispatched && SystemClock.elapsedRealtime() - lastTap >= 180L) {
                    viewerDispatched = true;
                    showOnce();
                }
                SystemClock.sleep(20);
            }
            Dbg.i(TAG, "TG viewer tap=" + i + " quiet=" + quiet + " afterTapMs="
                    + (SystemClock.elapsedRealtime() - lastTap));
            if (quiet) {
                if (!viewerDispatched && !sameWindow()) return;
                viewerDispatched = true;
                showOnce();
                SystemClock.sleep(240);
                // The overlay can now obscure the viewer. Recheck its exact
                // window ID and bounds at resume, after the overlay is gone.
                if (!MediaGuard.musicActive(app) && !UserInput.anySince(since, app.getPackageName())) {
                    if (viewerStart != null) {
                        TelegramTime stopped = validBar() ? timeOf(viewerBar) : null;
                        if (!viewerStart.plausibleStop(stopped)) {
                            Dbg.i(TAG, "TG skip resume: paused timeline unavailable or changed");
                            return;
                        }
                        held = stopped;
                        Dbg.i(TAG, "TG timeline held pos=" + held.position + " total=" + held.duration);
                    }
                    viewerPaused = true;
                    Dbg.i(TAG, "TG viewer pause confirmed");
                    sampleTime("paused", true);
                }
                return;
            }
        }
    }

    private void sampleTime(String phase, boolean refresh) {
        try {
            AccessibilityNodeInfo n = viewerMode ? viewerBar : seek;
            if (n == null || (refresh && !n.refresh()) || n.getWindowId() != window
                    || !pkg.contentEquals(String.valueOf(n.getPackageName()))
                    || !"android.widget.SeekBar".contentEquals(String.valueOf(n.getClassName()))
                    || !bottomBar(n)) return;
            Dbg.i(TAG, "TG time phase=" + phase + " visible=" + n.isVisibleToUser()
                    + " " + TelegramTime.describe(n.getText()));
        } catch (RuntimeException ignored) {
            // Diagnostic sampling must not interfere with pause or resume.
        }
    }

    private boolean validBar() {
        try {
            return viewerBar.refresh() && viewerBar.getWindowId() == window
                    && "android.widget.SeekBar".contentEquals(String.valueOf(viewerBar.getClassName()))
                    && pkg.contentEquals(String.valueOf(viewerBar.getPackageName()))
                    && bottomBar(viewerBar);
        } catch (RuntimeException stale) {
            return false;
        }
    }

    private boolean bottomBar(AccessibilityNodeInfo node) {
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        return b.width() >= bounds.width() * 0.6 && b.centerY() > bounds.top + bounds.height() * 0.6;
    }

    private int remaining = 180, bars, parsed;

    private TelegramTime timeOf(AccessibilityNodeInfo n) {
        TelegramTime t = TelegramTime.parse(n.getText());
        return t != null ? t : TelegramTime.parse(n.getContentDescription());
    }

    private boolean scan(AccessibilityNodeInfo n, int depth) {
        if (n == null) return true;
        if (--remaining < 0 || depth > 24) return false;
        if ("android.widget.SeekBar".contentEquals(String.valueOf(n.getClassName()))) {
            bars++;
            TelegramTime time = timeOf(n);
            if (time != null) parsed++;
            boolean bottom = bottomBar(n);
            Dbg.i(TAG, "TG bar visible=" + n.isVisibleToUser() + " bottom=" + bottom
                    + " textLen=" + android.text.TextUtils.getTrimmedLength(n.getText() == null ? "" : n.getText())
                    + " descLen=" + (n.getContentDescription() == null ? 0 : n.getContentDescription().length())
                    + " range=" + (n.getRangeInfo() != null) + " parsed=" + (time != null));
            if (bars == 1) {
                if (bottom && TelegramTime.totalFirst(n.getText())) {
                    // Keep the fast reveal path. Do not wait 1100 ms for a second time sample.
                    if (time == null) return false;
                    viewerStart = time;
                    viewerBar = AccessibilityNodeInfo.obtain(n);
                } else if (time != null && bottom) seek = AccessibilityNodeInfo.obtain(n);
                else viewerBar = AccessibilityNodeInfo.obtain(n);
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            try {
                if (!scan(child, depth + 1)) return false;
            } finally {
                if (child != null) child.recycle();
            }
        }
        return true;
    }

    private boolean sameWindow() {
        if (UserInput.anySince(since, app.getPackageName())) return false;
        if (viewerMode) {
            Rect b = new Rect();
            return A11yService.telegramViewer(pkg, b) == window && bounds.equals(b);
        }
        AccessibilityNodeInfo root = A11yService.focusedRoot(pkg);
        if (root == null) return false;
        Rect current = new Rect();
        try {
            root.getBoundsInScreen(current);
            return root.getWindowId() == window && bounds.equals(current);
        } finally {
            root.recycle();
        }
    }

    private TelegramTime read() {
        return sameWindow() && seek.refresh() ? timeOf(seek) : null;
    }

    private boolean tap(boolean resume, boolean reveal) {
        int x = reveal ? bounds.left + bounds.width() / 4 : bounds.centerX();
        return A11yService.tapChecked(pkg, x, bounds.centerY(), "telegram", () ->
                MediaGuard.gestureSafe(app) && (resume ? !MediaGuard.musicActive(app) && canResume()
                       : !cancelled && MediaGuard.musicActive(app) && sameWindow()));
    }
}
