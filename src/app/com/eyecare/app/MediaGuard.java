package com.eyecare.app;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 通知监听版媒体暂停/恢复。
 *
 * <p>只依赖 MediaSession（通知使用权可用即可）：暂停会话、确认会话离开播放态。
 * 对“会话永远报 STOPPED、但确实在响”的前台视频（这类会话），
 * 用系统级 {@code isMusicActive()} 与无障碍拿到的前台应用做兜底：
 * 对话该前台应用的可暂停会话补发一次 pause。不读 dumpsys、不依赖外部 shell 服务，
 * 只允许受控的全局暂停键，绝不发送全局播放键。
 *
 * <p>归属只认“确认安静之后”的会话指纹（position + lastPositionUpdateTime）。
 * 恢复前指纹被改动、或同一包匹配到多个会话（歧义），一律不恢复：
 * 宁可不恢复，也不误恢复用户自己放起来的东西。
 */
public final class MediaGuard {

    static final String TAG = "eyecare-media";

    private static final String PREFS = "media_guard";
    private static final String KEY_OWNED = "owned";

    /** 会话 pause 后等确认的预算。 */
    private static final long PAUSE_BUDGET_MS = 900L;
    private static final long RESUME_BUDGET_MS = 700L;
    private static final long POLL_MS = 40L;
    /** 休息结束 3 秒后检查遗漏的关闭回调，浮层仍在时继续等待。 */
    private static final long TAIL_MS = 3000L;
    /** 前台视频“按一次又起播”时，最多再补两轮。 */
    private static final long RETRY_BUDGET_MS = 3000L;
    private static final int RETRY_MAX = 3;
    /** 媒体键暂停后等安静：本地播放器比会话暂停慢。 */
    private static final long KEY_PAUSE_BUDGET_MS = 1200L;
    /** 恢复前留给用户“刚关掉提醒页马上有动作”的观察窗。 */
    private static final long KEY_OBSERVE_MS = 400L;
    private static final long KEY_VERIFY_BUDGET_MS = 1200L;

    private static MediaGuard inst;

    private final Object L = new Object();
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public java.lang.Thread newThread(Runnable r) {
            java.lang.Thread t = new java.lang.Thread(r, "eyecare-guard");
            t.setDaemon(true);
            return t;
        }
    });

    private volatile Context app;
    private int round;
    private boolean active;
    private boolean recovering;

    /** 快照时刻系统级“有没有媒体在响”。 */
    private boolean preActive;
    /** 快照时刻前台应用（用于覆盖层挡住前台时兜底）。 */
    private String preFg;
    private final Map<String, List<MediaController>> prePlaying = new HashMap<>();
    private final Map<Object, String> preIds = new HashMap<>();

    private final List<MediaGuardCore.Owned> owned = new ArrayList<MediaGuardCore.Owned>();
    private boolean pausing(int r) {
        synchronized (L) { return active && r == round; }
    }

    private boolean resuming(int r) {
        synchronized (L) { return !active && r == round; }
    }

    static synchronized MediaGuard get() {
        if (inst == null) inst = new MediaGuard();
        return inst;
    }

    /** 通知监听可用时才允许暂停媒体。 */
    static boolean available(Context c) {
        return c != null && MediaCtrl.canRead(c);
    }

    static void snapshot(Context c) {
        get().doSnapshot(c);
    }

    static void begin(Context c, int breakSec) {
        get().doBegin(c, breakSec, null);
    }

    static void end() {
        get().doEnd(false);
    }

    static void endSync() {
        get().doEnd(true);
    }

    static void recover(Context c) {
        get().doRecover(c);
    }

    static int ownedCount() {
        MediaGuard g = get();
        synchronized (g.L) {
            return g.owned.size();
        }
    }

    // ---------------------------------------------------------------- 基础判断

    private static boolean inCall(Context c) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            return am != null && MediaGuardCore.callActive(am.getMode());
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean hasBackgroundSession(Context c, String foreground) {
        if (inCall(c) || !musicActive(c)) return false;
        List<MediaController> sessions = MediaCtrl.sessions(c);
        boolean other = false;
        for (MediaController mc : sessions) {
            PlaybackState ps = stateOf(mc);
            if (ps == null || !MediaGuardCore.shouldPause(ps.getState())) continue;
            if (foreground.equals(pkgOf(mc))) return false;
            if (canPause(mc) && !skipPkg(c, pkgOf(mc))) other = true;
        }
        return other;
    }

    static void beginSessions(Context c, int seconds, TelegramVideo video) {
        get().doBegin(c, seconds + 4, video);
    }

    static boolean gestureSafe(Context c) {
        return !inCall(c) && screenOn(c) && !keyguardLocked(c);
    }

    static boolean telegramOnly(Context c) {
        return available(c) && !inCall(c) && !anySessionPlaying(MediaCtrl.sessions(c));
    }

    static boolean musicActive(Context c) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isMusicActive();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean canPause(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            return ps != null && (ps.getActions() & (PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE)) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean hasPlay(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            return ps != null && (ps.getActions() & (PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE)) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static PlaybackState stateOf(MediaController mc) {
        try {
            return mc.getPlaybackState();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String pkgOf(MediaController mc) {
        try {
            return mc.getPackageName();
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean skipPkg(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        try {
            if (pkg.equals(c.getPackageName())) return true;
        } catch (Throwable ignored) {
            // ignore
        }
        try {
            return MediaCtrl.systemPkg(pkg);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String foreground(Context c) {
        String p = null;
        try {
            p = Foreground.fromA11y();
        } catch (Throwable ignored) {
            // ignore
        }
        if (p == null || p.isEmpty()) {
            try {
                p = Foreground.fromUsage(c);
            } catch (Throwable ignored) {
                // ignore
            }
        }
        if (p == null || p.isEmpty()) return null;
        if ("com.android.systemui".equals(p)) return null;
        try {
            if (p.equals(c.getPackageName())) return null;
        } catch (Throwable ignored) {
            // ignore
        }
        return p;
    }

    private static long now() {
        return android.os.SystemClock.elapsedRealtime();
    }

    private static void sleep(long ms) {
        try {
            java.lang.Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            java.lang.Thread.currentThread().interrupt();
        }
    }

    /** 等到系统安静，或预算用尽；返回最后一次判断。 */
    private static boolean waitQuiet(Context c, long budgetMs) {
        long until = now() + Math.max(0L, budgetMs);
        boolean quiet = !musicActive(c);
        while (!quiet && now() < until) {
            sleep(POLL_MS);
            quiet = !musicActive(c);
        }
        return quiet;
    }

    /** 前台是本地播放器、会话又不可信时，唯一还能用的“暂停”通道。 */
    private void sendMediaKeyPause() {
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            long t = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(t, t,
                    KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(t, t + 1,
                    KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
        } catch (Throwable t) {
            Dbg.w(TAG, "media-key pause: " + t);
        }
    }

    /** 除前台包外，是否还有会话明确在播（有就绝不能发全局媒体键，免得误伤）。 */
    private static boolean anyOtherPlaying(Map<String, List<MediaController>> by, String pkg) {
        for (Map.Entry<String, List<MediaController>> en : by.entrySet()) {
            if (pkg != null && pkg.equals(en.getKey())) continue;
            if (anySessionPlaying(en.getValue())) return true;
        }
        return false;
    }

    private static boolean screenOn(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isInteractive();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean keyguardLocked(Context c) {
        try {
            KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            return true;
        }
    }

    private static Map<String, List<MediaController>> group(List<MediaController> list) {
        Map<String, List<MediaController>> map = new HashMap<String, List<MediaController>>();
        if (list == null) return map;
        for (MediaController mc : list) {
            String pkg = pkgOf(mc);
            if (pkg == null || pkg.isEmpty()) continue;
            List<MediaController> l = map.get(pkg);
            if (l == null) {
                l = new ArrayList<MediaController>();
                map.put(pkg, l);
            }
            l.add(mc);
        }
        return map;
    }

    private static boolean anySessionPlaying(List<MediaController> list) {
        if (list == null || list.isEmpty()) return false;
        for (MediaController mc : list) {
            PlaybackState ps = stateOf(mc);
            if (ps != null && MediaGuardCore.shouldPause(ps.getState())) return true;
        }
        return false;
    }

    private static boolean anySessionPlaying(Context c, Map<String, List<MediaController>> by, String pkg) {
        List<MediaController> l = by.get(pkg);
        return anySessionPlaying(l);
    }

    private static MediaGuardCore.Fp fpOf(MediaController mc, String pkg) {
        PlaybackState ps = stateOf(mc);
        if (ps == null) return null;
        return new MediaGuardCore.Fp(pkg, ps.getState(), ps.getPosition(), ps.getLastPositionUpdateTime(),
                mc.getSessionToken(), mediaId(mc));
    }

    private static String mediaId(MediaController mc) {
        String id = null;
        try {
            android.media.MediaMetadata metadata = mc.getMetadata();
            if (metadata != null) id = metadata.getString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID);
        } catch (RuntimeException ignored) { }
        return id;
    }

    private static String shortPkg(String pkg) {
        if (pkg == null) return "";
        int i = pkg.lastIndexOf('.');
        return i >= 0 ? pkg.substring(i + 1) : pkg;
    }

    private static String join(Collection<String> set) {
        StringBuilder sb = new StringBuilder();
        for (String s : set) {
            if (s == null || s.isEmpty()) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(shortPkg(s));
        }
        return sb.toString();
    }

    private static String name(String pkg) {
        return pkg == null ? "" : shortPkg(pkg);
    }

    private static void put(Map<String, List<MediaController>> map, String pkg, MediaController mc) {
        List<MediaController> l = map.get(pkg);
        if (l == null) {
            l = new ArrayList<MediaController>();
            map.put(pkg, l);
        }
        for (MediaController old : l) {
            if (old.getSessionToken().equals(mc.getSessionToken())) return;
        }
        l.add(mc);
    }

    // ---------------------------------------------------------------- 生命周期

    private void doSnapshot(final Context c) {
        if (c == null) return;
        app = c;
        final boolean a = !inCall(c) && musicActive(c);
        final String fg = foreground(c);
        // Read the foreground session before addView can change playback.
        Map<String, List<MediaController>> playing = new HashMap<>();
        Map<Object, String> ids = new HashMap<>();
        if (a && fg != null) {
            for (MediaController mc : MediaCtrl.sessions(c)) {
                if (!fg.equals(pkgOf(mc))) continue;
                PlaybackState ps = stateOf(mc);
                if (ps != null && MediaGuardCore.shouldPause(ps.getState())) {
                    put(playing, fg, mc);
                    ids.put(mc.getSessionToken(), mediaId(mc));
                }
            }
        }
        synchronized (L) {
            preActive = a;
            preFg = fg;
            prePlaying.clear();
            prePlaying.putAll(playing);
            preIds.clear();
            preIds.putAll(ids);
        }
        Dbg.i(TAG, "GUARD snapshot audible=" + a + " fg=" + name(fg)
                + " foregroundPlaying=" + join(playing.keySet()));
    }

    private TelegramVideo mixedVideo;

    private void doBegin(Context c, int breakSec, TelegramVideo video) {
        if (c == null) return;
        app = c;
        final int r;
        synchronized (L) {
            r = ++round;
            mixedVideo = video;
            active = true;
            recovering = false;
            owned.clear();
            persistLocked("");
        }
        Dbg.i(TAG, "GUARD begin round=" + r + " break=" + breakSec + "s");
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (L) {
                    if (!active || round != r) return;
                }
                if (Overlay.get().isShowing()) {
                    h.postDelayed(this, 1000L);
                    return;
                }
                doEnd(false);
            }
        }, Math.max(1000L, breakSec * 1000L + TAIL_MS));
        io.execute(new Runnable() {
            @Override
            public void run() {
                pauseRound(r, video != null);
            }
        });
    }

    private static boolean hasKey(List<MediaGuardCore.Owned> entries) {
        for (MediaGuardCore.Owned o : entries) if (o.keyPaused()) return true;
        return false;
    }

    private void doEnd(boolean sync) {
        final List<MediaGuardCore.Owned> snap;
        final int r;
        final TelegramVideo video;
        synchronized (L) {
            r = round;
            if (!active) return;
            video = mixedVideo;
            mixedVideo = null;
            active = false;
            snap = new ArrayList<MediaGuardCore.Owned>(owned);
            owned.clear();
            persistLocked(MediaGuardCore.encode(snap));
        }
        if (snap.isEmpty()) {
            Dbg.i(TAG, "GUARD end round=" + r + "（本轮没有会话级名册）");
            return;
        }
        Dbg.i(TAG, "GUARD end round=" + r + " owned=" + snap.size());
        if (sync && video == null && !hasKey(snap)) {
            resumeRound(r, snap, false);
        } else {
            io.execute(new Runnable() {
                @Override
                public void run() {
                    if (video != null) video.awaitGesture();
                    resumeRound(r, snap, true);
                }
            });
        }
    }

    private void doRecover(Context c) {
        if (c == null) return;
        app = c;
        List<MediaGuardCore.Owned> saved;
        synchronized (L) {
            if (active || recovering || round != 0) return;
            saved = loadOwned(c);
            recovering = !saved.isEmpty();
        }
        if (saved.isEmpty()) return;
        final List<MediaGuardCore.Owned> usable = new ArrayList<MediaGuardCore.Owned>();
        long t = System.currentTimeMillis();
        for (MediaGuardCore.Owned o : saved) {
            if (MediaGuardCore.recoverable(o, t, now())) usable.add(o);
        }
        if (usable.isEmpty()) {
            persist("");
            return;
        }
        Dbg.i(TAG, "GUARD recover entries=" + usable.size());
        io.execute(new Runnable() {
            @Override
            public void run() {
                resumeRound(0, usable, true);
            }
        });
    }

    // ---------------------------------------------------------------- 暂停

    private void pauseRound(int r, boolean sessionsOnly) {
        long t0 = now();
        final long startedAt = System.currentTimeMillis();
        if (inCall(app) || !available(app)) {
            Dbg.i(TAG, "GUARD skip pause: call or permission");
            return;
        }
        List<MediaController> all = MediaCtrl.sessions(app);
        Map<String, List<MediaController>> by = group(all);

        Map<String, List<MediaController>> prePlayingCopy;
        Map<Object, String> initialIds;
        boolean preActiveCopy;
        String preFgCopy;
        synchronized (L) {
            if (!active || round != r) {
                Dbg.i(TAG, "GUARD pause round=" + r + " 已结束，跳过");
                return;
            }
            prePlayingCopy = new HashMap<>(prePlaying);
            initialIds = new HashMap<>(preIds);
            preIds.clear();
            prePlaying.clear();
            preActiveCopy = preActive;
            preFgCopy = preFg;
        }

        boolean active0 = musicActive(app);
        String fg = foreground(app);
        if (fg == null) fg = preFgCopy;
        if (fg != null && skipPkg(app, fg)) fg = null;

        Set<String> targetPkgs = new LinkedHashSet<String>();
        Set<String> sentPkgs = new LinkedHashSet<String>();
        Set<String> adoptOnly = new LinkedHashSet<String>();

        Map<String, List<MediaController>> sent = new HashMap<String, List<MediaController>>();

        // 只认领浮层前确实在播、浮层后已暂停的前台会话。后台音乐可能仍在响。
        if (!sessionsOnly && preActiveCopy && fg != null && fg.equals(preFgCopy)
                && prePlayingCopy.containsKey(fg) && !anySessionPlaying(app, by, fg)
                && (!active0 || anyOtherPlaying(by, fg))) {
            adoptOnly.add(fg);
            targetPkgs.add(fg);
            Dbg.i(TAG, "GUARD pause overlay-self-stopped=" + name(fg) + " round=" + r);
        }

        // 1) 会话明确报“在播”的，直接 pause
        for (Map.Entry<String, List<MediaController>> en : by.entrySet()) {
            String pkg = en.getKey();
            if (skipPkg(app, pkg) || adoptOnly.contains(pkg)) continue;
            for (MediaController mc : en.getValue()) {
                PlaybackState ps = stateOf(mc);
                if (ps == null || !MediaGuardCore.shouldPause(ps.getState())) continue;
                if (!canPause(mc) || !pausing(r) || inCall(app)) continue;
                try {
                    initialIds.put(mc.getSessionToken(), mediaId(mc));
                    mc.getTransportControls().pause();
                } catch (Throwable t) {
                    Dbg.w(TAG, "pause " + name(pkg) + ": " + t);
                    continue;
                }
                sentPkgs.add(pkg);
                targetPkgs.add(pkg);
                put(sent, pkg, mc);
            }
        }

        boolean quiet = waitQuiet(app, sentPkgs.isEmpty() ? 120L : 650L);

        // 2) 系统还在响：前台视频这类“会话报 STOPPED”的，先试 transport；本地播放器
        //    不认 transport，再补一次受控媒体键。只发一次，确认安静后记“媒体键归属”。
        String keyPkg = null;
        boolean keyResumeReady = false;
        if (!sessionsOnly && pausing(r) && !inCall(app) && !quiet && fg != null && !TelegramVideo.supports(fg) && !adoptOnly.contains(fg)) {
            if (weirdSessionsOf(fg)) {
                if (pausing(r) && !inCall(app) && fg.equals(foreground(app)) && !anyOtherPlaying(group(MediaCtrl.sessions(app)), fg)) {
                    sendMediaKeyPause();
                    quiet = waitQuiet(app, KEY_PAUSE_BUDGET_MS);
                    if (quiet) {
                        keyPkg = fg;
                        keyResumeReady = waitPlayControl(fg, 700L);
                        targetPkgs.add(fg);
                        Dbg.i(TAG, "GUARD pause key fg=" + name(fg) + " quiet=true ready="
                                + keyResumeReady + " round=" + r);
                    } else {
                        Dbg.i(TAG, "GUARD pause key fg=" + name(fg) + " quiet=false round=" + r);
                    }
                } else {
                    Dbg.i(TAG, "GUARD pause key skip gate fg=" + name(fg) + " round=" + r);
                }
            } else if (pauseSessionsOf(r, fg, sent, sentPkgs, initialIds)
                    || (sent.containsKey(fg) && anySessionPlaying(sent.get(fg)))) {
                targetPkgs.add(fg);
                Dbg.i(TAG, "GUARD pause fg=" + name(fg) + " sent=true round=" + r);
                quiet = waitQuiet(app, PAUSE_BUDGET_MS);
                // 抖音这类前台短视频：会话接受 transport.pause，但播放器不执行。
                // 仅在确认没有其他在用音频、且不在通话中时，补一次受控媒体键。
                if (!quiet) {
                    String fgNow = foreground(app);
                    if (fgNow == null || !fg.equals(fgNow)) {
                        Dbg.i(TAG, "GUARD pause key fallback skip foreground fg=" + name(fg)
                                + " now=" + name(fgNow) + " round=" + r);
                    } else if (pausing(r) && !inCall(app) && fg.equals(foreground(app)) && !anyOtherPlaying(group(MediaCtrl.sessions(app)), fg)) {
                        sendMediaKeyPause();
                        quiet = waitQuiet(app, KEY_PAUSE_BUDGET_MS);
                        if (quiet) {
                            keyPkg = fg;
                            keyResumeReady = waitPlayControl(fg, 700L);
                            Dbg.i(TAG, "GUARD pause key fallback fg=" + name(fg) + " quiet=true ready="
                                    + keyResumeReady + " round=" + r);
                        } else {
                            Dbg.i(TAG, "GUARD pause key fallback fg=" + name(fg) + " quiet=false round=" + r);
                        }
                    } else {
                        Dbg.i(TAG, "GUARD pause key fallback skip gate fg=" + name(fg) + " round=" + r);
                    }
                }
            }
        }

        // 3) 滑动视频这类：pause 落在旧视频上，新视频又起播；刷新前台再补，最多 3 次
        if (!sessionsOnly && pausing(r) && !inCall(app) && !quiet) {
            int tries = 0;
            long retryUntil = now() + RETRY_BUDGET_MS;
            while (tries < RETRY_MAX && now() < retryUntil) {
                String f2 = foreground(app);
                if (f2 == null || skipPkg(app, f2) || adoptOnly.contains(f2)) f2 = preFgCopy;
                if (f2 == null || skipPkg(app, f2) || adoptOnly.contains(f2)) break;
                if (TelegramVideo.supports(f2) || weirdSessionsOf(f2)) break;
                if (!pauseSessionsOf(r, f2, sent, sentPkgs, initialIds)) break;
                tries++;
                targetPkgs.add(f2);
                Dbg.i(TAG, "GUARD pause retry fg=" + name(f2) + " n=" + tries + " round=" + r);
                quiet = waitQuiet(app, 700L);
                if (quiet) break;
            }
        }


        // Audio may stop before the player publishes PAUSED. Bound the wait
        // and never resend pause just because a state update is delayed.
        long settleUntil = now() + 450L;
        while (now() < settleUntil && !inCall(app)) {
            boolean pending = false;
            for (List<MediaController> targets : sent.values()) {
                if (anySessionPlaying(targets)) { pending = true; break; }
            }
            if (!pending) break;
            sleep(POLL_MS);
        }

        long nowMs = System.currentTimeMillis();
        final boolean quietNow = !musicActive(app);
        int ok = 0;
        int fail = 0;
        StringBuilder detail = new StringBuilder();
        List<MediaGuardCore.Owned> added = new ArrayList<MediaGuardCore.Owned>();
        for (String pkg : targetPkgs) {

            // Prefer a confirmed transport session to UI recovery even if a
            // pause key was required. Never restore both for one action.
            if (keyPkg != null && keyPkg.equals(pkg) && !hasPausedTarget(sent.get(pkg))) {
                // 媒体键归属：只认“系统确实安静了”，没有会话指纹可存。
                if (!quietNow) {
                    fail++;
                    if (detail.length() > 0) detail.append(',');
                    detail.append(name(pkg)).append("=KEY_FAIL");
                } else {
                    added.add(new MediaGuardCore.Owned(pkg, 0L, MediaGuardCore.AUDIO_ONLY,
                            nowMs, r, MediaGuardCore.SRC_KEY, keyResumeReady));
                    ok++;
                    if (detail.length() > 0) detail.append(',');
                    detail.append(name(pkg)).append(keyResumeReady ? "=KEY_READY" : "=KEY_PAUSE_ONLY");
                }
                continue;
            }
            // Only controllers actually paused by this round (or observed
            // playing before the overlay) may contribute a resume entry.
            List<MediaController> targets = adoptOnly.contains(pkg) ? prePlayingCopy.get(pkg) : sent.get(pkg);
            int count = 0;
            if (targets == null || UserInput.touchedSince(pkg, startedAt)) {
                fail++;
                continue;
            }
            for (MediaController mc : targets) {
                MediaGuardCore.Fp fp = fpOf(mc, pkg);
                if (fp == null || !hasPlay(mc) || !MediaGuardCore.pauseConfirmed(fp.state)
                        || fp.state == PlaybackState.STATE_CONNECTING) continue;
                String before = initialIds.get(fp.token);
                if (before != null && !before.equals(fp.mediaId)) continue;
                if (fp.state != PlaybackState.STATE_PAUSED && !quietNow) continue;
                added.add(new MediaGuardCore.Owned(pkg, fp.position, fp.updated, nowMs, r,
                        MediaGuardCore.SRC_SESSION, false, fp.token, fp.mediaId));
                count++;
            }
            ok += count;
            if (count == 0) fail++;
            if (detail.length() > 0) detail.append(',');
            detail.append(name(pkg)).append(count > 0 ? "=OK" : "=FAIL");
        }

        boolean deliver;
        synchronized (L) {
            if (active && round == r) {
                owned.addAll(added);
                persistLocked();
                deliver = true;
            } else {
                deliver = false;
            }
        }
        if (!deliver && !added.isEmpty() && resuming(r)) {
            Dbg.i(TAG, "GUARD pause round=" + r + " 已被结束，立即撤销 " + added.size());
            resumeRound(r, added, false);
        }

        Dbg.i(TAG, "GUARD pause sessions=" + describe(by) + " target=" + join(targetPkgs)
                + " sent=" + sentPkgs.size() + (keyPkg == null ? "" : " key=" + name(keyPkg))
                + " round=" + r);
        long took = now() - t0;
        Dbg.i(TAG, "GUARD pause round=" + r + " took=" + took + "ms ok=" + ok + " fail=" + fail
                + " audio=" + (musicActive(app) ? 1 : 0) + (quietNow ? " quiet=true" : " quiet=false")
                + " [" + detail + "]");
    }

    /** 会话状态不可用（null 或非常规值）的包：本地视频播放器常见。 */
    private boolean weirdSessionsOf(String pkg) {
        try {
            for (MediaController mc : MediaCtrl.sessions(app)) {
                if (!pkg.equals(pkgOf(mc))) continue;
                PlaybackState ps = stateOf(mc);
                if (ps == null || ps.getState() > 8) return true;
            }
        } catch (Throwable t) {
            // ignore
        }
        return false;
    }

    private boolean pauseSessionsOf(int r, String pkg, Map<String, List<MediaController>> sent, Set<String> sentPkgs, Map<Object, String> initialIds) {
        List<MediaController> list;
        try {
            list = MediaCtrl.sessions(app);
        } catch (Throwable t) {
            return false;
        }
        boolean acted = false;
        int packageCount = 0;
        for (MediaController mc : list) if (pkg.equals(pkgOf(mc))) packageCount++;
        for (MediaController mc : list) {
            if (!pkg.equals(pkgOf(mc))) continue;
            List<MediaController> already = sent.get(pkg);
            if (!pausing(r) || inCall(app)) break;
            PlaybackState current = stateOf(mc);
            if (current == null || (!MediaGuardCore.shouldPause(current.getState())
                    && current.getState() != PlaybackState.STATE_STOPPED
                    && current.getState() != PlaybackState.STATE_NONE)) continue;
            // With several sessions a stale STOPPED entry may be an unrelated player.
            if (!MediaGuardCore.shouldPause(current.getState()) && (packageCount != 1
                    || anyOtherPlaying(group(list), pkg))) continue;
            if (already != null && already.stream().anyMatch(old ->
                    old.getSessionToken().equals(mc.getSessionToken()))) continue;
            // 有些前台视频的会话持续报告 STOPPED 或 NONE，actions 也不全，
            // 但收到 pause 仍会停住；前台应用又在出声，就照发，确认交给声音收敛判断。
            try {
                initialIds.put(mc.getSessionToken(), mediaId(mc));
                mc.getTransportControls().pause();
            } catch (Throwable t) {
                Dbg.w(TAG, "pause fg " + name(pkg) + ": " + t);
                continue;
            }
            put(sent, pkg, mc);
            sentPkgs.add(pkg);
            acted = true;
        }
        return acted;
    }

    private static boolean hasPausedTarget(List<MediaController> targets) {
        if (targets == null) return false;
        for (MediaController mc : targets) {
            PlaybackState ps = stateOf(mc);
            if (ps != null && ps.getState() == PlaybackState.STATE_PAUSED && hasPlay(mc)) return true;
        }
        return false;
    }

    private static String describe(Map<String, List<MediaController>> by) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<MediaController>> en : by.entrySet()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(name(en.getKey())).append(':');
            List<MediaController> l = en.getValue();
            for (int i = 0; i < l.size(); i++) {
                PlaybackState ps = stateOf(l.get(i));
                if (i > 0) sb.append('|');
                sb.append(ps == null ? "?" : String.valueOf(ps.getState()));
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- 恢复

    private void resumeRound(int r, List<MediaGuardCore.Owned> entries, boolean wait) {
        if (entries == null || entries.isEmpty() || !resuming(r)) return;
        // Never attempt two restores for the same live session.
        Set<Object> dispatched = new HashSet<>();
        long t0 = now();
        List<MediaController> list;
        try {
            list = MediaCtrl.sessions(app);
        } catch (Throwable t) {
            list = new ArrayList<MediaController>();
        }
        Map<String, List<MediaController>> by = group(list);
        // 【M12】刚重启通知监听时，活跃会话列表可能还没拉齐：隐藏播放器会等几百毫秒才重新上报。
        // 只在“某条名册连一个会话都没有”时轮询，避免正常恢复被拖延。
        if (wait) {
            for (int i = 0; i < 5 && resuming(r); i++) {
                boolean missing = false;
                for (MediaGuardCore.Owned o : entries) {
                    if (o == null || o.pkg == null) continue;
                    // 媒体键暂停的播放器会话本就不在列表里，恢复靠记住的屏幕坐标，不用等会话上报。
                    if (o.keyPaused()) continue;
                    List<MediaController> ps = by.get(o.pkg);
                    if (ps == null || ps.isEmpty()) { missing = true; break; }
                }
                if (!missing) break;
                sleep(300L);
                try {
                    list = MediaCtrl.sessions(app);
                } catch (Throwable t) {
                    list = new ArrayList<MediaController>();
                }
                by = group(list);
            }
        }
        List<String> attempted = new ArrayList<String>();
        Set<String> skipped = new LinkedHashSet<String>();

        for (MediaGuardCore.Owned o : entries) {
            if (o == null || o.pkg == null || o.pkg.isEmpty()) continue;
            if (!resuming(r) || inCall(app) || !available(app)) { skipped.add(o.pkg); continue; }
            if (UserInput.touchedSince(o.pkg, o.atMs)) {
                skipped.add(o.pkg);
                continue;
            }
            if (o.keyPaused()) {
                try {
                    resumeKey(o, r, attempted, skipped);
                } catch (RuntimeException e) {
                    skipped.add(o.pkg);
                    Dbg.w(TAG, "GUARD key control unavailable: " + e);
                }
                continue;
            }
            List<MediaController> pkgSessions = by.get(o.pkg);
            if (o.token == null && (anySessionPlaying(pkgSessions) || pkgSessions == null || pkgSessions.size() != 1)) {
                skipped.add(o.pkg);
                Dbg.i(TAG, "GUARD resume skip (恢复时会话不唯一或已播放) " + name(o.pkg) + " round=" + r);
                continue;
            }
            List<MediaController> cands = new ArrayList<MediaController>();
            if (pkgSessions != null) {
                for (MediaController mc : pkgSessions) {
                    if (hasPlay(mc)) cands.add(mc);
                }
            }
            MediaController target = null;
            boolean ambiguous = false;
            for (MediaController mc : cands) {
                MediaGuardCore.Fp fp = fpOf(mc, o.pkg);
                if (fp == null) continue;
                if (!MediaGuardCore.resumeMatch(o, fp)) continue;
                if (target != null) {
                    ambiguous = true;
                    break;
                }
                target = mc;
            }
            // No package-only fallback: a unique candidate can still be a
            // replacement player, changed track or a manually paused session.
            if (target != null && (ambiguous || !resuming(r) || inCall(app) || UserInput.touchedSince(o.pkg, o.atMs)
                    || !MediaGuardCore.resumeMatch(o, fpOf(target, o.pkg)))) target = null;
            if (target == null) {
                skipped.add(o.pkg);
                Dbg.i(TAG, "GUARD resume skip (已被改动/会话已消失) " + name(o.pkg) + " round=" + r);
                continue;
            }
            if (!dispatched.add(target.getSessionToken())) continue;
            try {
                target.getTransportControls().play();
                attempted.add(o.pkg);
            } catch (Throwable t) {
                skipped.add(o.pkg);
                Dbg.w(TAG, "resume " + name(o.pkg) + ": " + t);
            }
        }

        if (!attempted.isEmpty()) {
            long budget = wait ? RESUME_BUDGET_MS : 250L;
            long until = now() + budget;
            while (now() < until && !musicActive(app)) {
                sleep(POLL_MS);
            }
            // 会话状态上报比音频晚几十到几百毫秒，给日志一个稳定窗口
            if (wait) {
                long settle = now() + 300L;
                while (now() < settle) sleep(60L);
            }
        }

        boolean audio = musicActive(app);
        Map<String, List<MediaController>> after = group(MediaCtrl.sessions(app));
        StringBuilder detail = new StringBuilder();
        int playing = 0;
        for (String pkg : attempted) {
            boolean p = anySessionPlaying(after.get(pkg));
            if (p) playing++;
            if (detail.length() > 0) detail.append(',');
            detail.append(name(pkg)).append(p ? "=PLAY" : "=NO_PLAY");
        }
        for (String pkg : skipped) {
            if (detail.length() > 0) detail.append(',');
            detail.append(name(pkg)).append("=SKIP");
        }
        Dbg.i(TAG, "GUARD resume took=" + (now() - t0) + "ms audio=" + (audio ? 1 : 0)
                + " playing=" + playing + "/" + attempted.size() + " [" + detail + "]");

        // 休息结束之后不再保留名册：拉起来的会话由用户/应用自己接管。
        // 若恢复期间新的一轮已经开始（round 变了），不能清掉新一轮的名册。
        synchronized (L) {
            if (!active && round == r) {
                owned.clear();
                persistLocked();
            }
        }
    }

    /**
     * 媒体键暂停的恢复：本地播放器不认控制器，只能在它自己的播放页上点“播放”。
     * 四个条件缺一不可：仍是前台、屏幕亮且未锁、用户没动过、控件唯一。
     */
    private void resumeKey(MediaGuardCore.Owned o, int r,
                           List<String> attempted, Set<String> skipped) {
        String pkg = o.pkg;
        String self = app == null ? null : app.getPackageName();
        if (UserInput.touchedSince(pkg, o.atMs)) {
            skipped.add(pkg);
            Dbg.i(TAG, "GUARD resume key skip (user touched) " + name(pkg) + " round=" + r);
            return;
        }
        if (inCall(app) || !screenOn(app) || keyguardLocked(app)) {
            skipped.add(pkg);
            Dbg.i(TAG, "GUARD resume key skip (screen/call) " + name(pkg) + " round=" + r);
            return;
        }
        String fg = foreground(app);
        if (fg == null || !pkg.equals(fg)) {
            skipped.add(pkg);
            Dbg.i(TAG, "GUARD resume key skip (fg=" + name(fg) + ") " + name(pkg) + " round=" + r);
            return;
        }
        // 提醒页刚撤：先等我们自己的窗口真正从窗口列表消失（最多 150ms），然后立刻
        // 点暂停时记住的“播放”坐标，不再固定等 400ms。用户最近 400ms 内动过则放弃。
        if (!o.resumeReady || self == null || !A11yService.waitOwnWindowGone(self, 500L)) {
            skipped.add(pkg);
            return;
        }
        // UserInput 记录的是 System.currentTimeMillis()，这里必须用同一时钟；
        // 之前误用 elapsedRealtime，导致“任何历史输入都算发生在 start 之后”。
        long start = System.currentTimeMillis();
        if (UserInput.anySince(start - KEY_OBSERVE_MS, self)) {
            skipped.add(pkg);
            Dbg.i(TAG, "GUARD resume key skip (user input) " + name(pkg) + " round=" + r
                    + " last=" + UserInput.lastDesc());
            return;
        }
        String f1 = foreground(app);
        if (f1 == null || !pkg.equals(f1)) {
            skipped.add(pkg);
            Dbg.i(TAG, "GUARD resume key skip (fg=" + name(f1) + ") " + name(pkg) + " round=" + r);
            return;
        }
        // Resolve the live control again. The previous screen coordinates can
        // now belong to a different control after rotation or relayout.
        boolean hasNode = A11yService.hasPlayControl(pkg);
        long scanUntil = now() + 1200L;
        while (!hasNode && now() < scanUntil) {
            if (UserInput.anySince(start, self)) {
                skipped.add(pkg);
                Dbg.i(TAG, "GUARD resume key skip (user input) " + name(pkg) + " round=" + r
                        + " last=" + UserInput.lastDesc());
                return;
            }
            String f3 = foreground(app);
            if (f3 == null || !pkg.equals(f3)) {
                skipped.add(pkg);
                Dbg.i(TAG, "GUARD resume key skip (fg changed) " + name(pkg) + " round=" + r);
                return;
            }
            sleep(80L);
            hasNode = A11yService.hasPlayControl(pkg);
        }
        if (!hasNode) {
            skipped.add(pkg);
            Dbg.i(TAG, "GUARD resume key no-node " + name(pkg) + " round=" + r
                    + " wins=" + A11yService.describeWindows());
            return;
        }
        Dbg.i(TAG, "GUARD resume key node ready=" + o.resumeReady + " " + name(pkg) + " round=" + r);
        if (!resuming(r) || inCall(app) || !screenOn(app) || keyguardLocked(app)
                || UserInput.anySince(start, self) || !pkg.equals(foreground(app))) return;
        int rc = A11yService.clickPlayUnique(pkg, () -> resuming(r) && gestureSafe(app)
                && !UserInput.anySince(start, self));
        if (rc == A11yService.CLICK_ALREADY) {
            attempted.add(pkg);
            Dbg.i(TAG, "GUARD resume key already-playing " + name(pkg) + " round=" + r);
            return;
        }
        if (rc != A11yService.CLICK_OK) {
            skipped.add(pkg);
            Dbg.i(TAG, "GUARD resume key no-node rc=" + rc + " " + name(pkg) + " round=" + r);
            return;
        }
        attempted.add(pkg);
        boolean ok = verifyPlaying(pkg);
        Dbg.i(TAG, "GUARD resume key click " + name(pkg) + " ok=" + ok + " round=" + r);
    }

    /** 暂停后控件通常要等一二百毫秒才画出来，投票等一下再决定 resumeReady。 */
    private static boolean waitPlayControl(String pkg, long budgetMs) {
        long until = now() + Math.max(0L, budgetMs);
        while (true) {
            if (A11yService.hasPlayControl(pkg)) return true;
            if (now() >= until) return false;
            sleep(80L);
        }
    }

    /** 点完之后：播放控件消失（翻成暂停或控件自动隐藏）或系统重新有声，都算恢复。 */
    private boolean verifyPlaying(String pkg) {
        long until = now() + KEY_VERIFY_BUDGET_MS;
        while (now() < until) {
            if (!A11yService.hasPlayControl(pkg)) return true;
            if (musicActive(app)) return true;
            sleep(80L);
        }
        return false;
    }

    // ---------------------------------------------------------------- 名册持久化

    private void persist(String raw) {
        synchronized (L) {
            persistLocked(raw);
        }
    }

    private void persistLocked() {
        persistLocked(MediaGuardCore.encode(owned));
    }

    private void persistLocked(String raw) {
        try {
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_OWNED, raw == null ? "" : raw).apply();
        } catch (Throwable t) {
            Dbg.w(TAG, "persist: " + t);
        }
    }

    private List<MediaGuardCore.Owned> loadOwned(Context c) {
        List<MediaGuardCore.Owned> out = new ArrayList<MediaGuardCore.Owned>();
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            out.addAll(MediaGuardCore.decode(sp.getString(KEY_OWNED, "")));
        } catch (Throwable t) {
            Dbg.w(TAG, "loadOwned: " + t);
        }
        return out;
    }

    private MediaGuard() {
    }
}
