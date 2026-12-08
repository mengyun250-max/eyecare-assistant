package com.eyecare.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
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
 * 对“会话永远报 STOPPED、但确实在响”的前台视频（抖音、直播这类），
 * 用系统级 {@code isMusicActive()} 与无障碍拿到的前台应用做兜底：
 * 对话该前台应用的可暂停会话补发一次 pause。不读 dumpsys、不依赖 Shizuku，
 * 也不发全局媒体键。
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
    /** 休息结束后再兜底 3 秒：提醒页异常卡住时也不把媒体永久停住。 */
    private static final long TAIL_MS = 3000L;
    /** 前台视频“按一次又起播”时，最多再补两轮。 */
    private static final long RETRY_BUDGET_MS = 3000L;
    private static final int RETRY_MAX = 3;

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

    private Context app;
    private int round;
    private boolean active;
    private long untilMs;

    /** 快照时刻系统级“有没有媒体在响”。 */
    private boolean preActive;
    /** 快照时刻前台应用（用于覆盖层挡住前台时兜底）。 */
    private String preFg;
    /** 快照里出现过的包（仅用于“覆盖层自己把前台视频停了”的辨认）。 */
    private final Set<String> preTracks = new LinkedHashSet<String>();
    /** 快照时刻会话报播放的包。 */
    private final Set<String> prePlaying = new LinkedHashSet<String>();
    private boolean snapDone;

    private final List<MediaGuardCore.Owned> owned = new ArrayList<MediaGuardCore.Owned>();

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
        get().doBegin(c, breakSec);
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

    private static boolean musicActive(Context c) {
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
            return ps != null && (ps.getActions() & PlaybackState.ACTION_PAUSE) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean hasPlay(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            return ps != null && (ps.getActions() & PlaybackState.ACTION_PLAY) != 0;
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

    private static boolean samePkg(String a, String b) {
        return a != null && b != null && a.equals(b);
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
        return new MediaGuardCore.Fp(pkg, ps.getState(), ps.getPosition(), ps.getLastPositionUpdateTime());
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
        if (!l.contains(mc)) l.add(mc);
    }

    // ---------------------------------------------------------------- 生命周期

    private void doSnapshot(final Context c) {
        if (c == null) return;
        app = c;
        final boolean a = !inCall(c) && musicActive(c);
        final String fg = foreground(c);
        synchronized (L) {
            preActive = a;
            preFg = fg;
            preTracks.clear();
            prePlaying.clear();
            snapDone = true;
        }
        Dbg.i(TAG, "GUARD snapshot audible=" + a + " fg=" + name(fg));
        io.execute(new Runnable() {
            @Override
            public void run() {
                Set<String> seen = new LinkedHashSet<String>();
                Set<String> playing = new LinkedHashSet<String>();
                try {
                    for (MediaController mc : MediaCtrl.sessions(c)) {
                        String pkg = pkgOf(mc);
                        if (pkg == null || pkg.isEmpty() || skipPkg(c, pkg)) continue;
                        seen.add(pkg);
                        PlaybackState ps = stateOf(mc);
                        if (ps != null && MediaGuardCore.shouldPause(ps.getState())) playing.add(pkg);
                    }
                } catch (Throwable t) {
                    Dbg.w(TAG, "snapshot: " + t);
                }
                if (!a) playing.clear();
                synchronized (L) {
                    preTracks.clear();
                    preTracks.addAll(seen);
                    prePlaying.clear();
                    prePlaying.addAll(playing);
                }
                Dbg.i(TAG, "GUARD tracks pre=" + join(seen) + " audio-playing=" + join(playing));
            }
        });
    }

    private void doBegin(Context c, int breakSec) {
        if (c == null) return;
        app = c;
        final int r;
        synchronized (L) {
            r = ++round;
            active = true;
            untilMs = now() + Math.max(1, breakSec) * 1000L;
            owned.clear();
        }
        persist("");
        Dbg.i(TAG, "GUARD begin round=" + r + " break=" + breakSec + "s");
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (L) {
                    if (!active || round != r) return;
                }
                doEnd(false);
            }
        }, Math.max(1000L, breakSec * 1000L + TAIL_MS));
        io.execute(new Runnable() {
            @Override
            public void run() {
                pauseRound(r);
            }
        });
    }

    private void doEnd(boolean sync) {
        final List<MediaGuardCore.Owned> snap;
        final int r;
        final boolean wasActive;
        synchronized (L) {
            r = round;
            wasActive = active;
            active = false;
            snap = new ArrayList<MediaGuardCore.Owned>(owned);
            owned.clear();
        }
        persist(MediaGuardCore.encode(snap));
        if (snap.isEmpty()) {
            if (wasActive) Dbg.i(TAG, "GUARD end round=" + r + "（本轮没有会话级名册）");
            return;
        }
        Dbg.i(TAG, "GUARD end round=" + r + " owned=" + snap.size());
        if (sync) {
            resumeRound(r, snap, false);
        } else {
            io.execute(new Runnable() {
                @Override
                public void run() {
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
            saved = loadOwned(c);
        }
        if (saved.isEmpty()) return;
        final List<MediaGuardCore.Owned> usable = new ArrayList<MediaGuardCore.Owned>();
        long t = System.currentTimeMillis();
        for (MediaGuardCore.Owned o : saved) {
            if (!MediaGuardCore.tooOldToRecover(o, t)) usable.add(o);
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

    private void pauseRound(int r) {
        long t0 = now();
        List<MediaController> all = MediaCtrl.sessions(app);
        Map<String, List<MediaController>> by = group(all);

        Set<String> preTracksCopy;
        Set<String> prePlayingCopy;
        boolean preActiveCopy;
        String preFgCopy;
        synchronized (L) {
            if (!active || round != r) {
                Dbg.i(TAG, "GUARD pause round=" + r + " 已结束，跳过");
                return;
            }
            preTracksCopy = new LinkedHashSet<String>(preTracks);
            prePlayingCopy = new LinkedHashSet<String>(prePlaying);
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
        Set<String> playedPaused = new LinkedHashSet<String>();
        Map<String, List<MediaController>> sent = new HashMap<String, List<MediaController>>();

        // 覆盖层出现前还在响、但出现后已经安静：前台视频自己按停了，只认领、不再发 pause
        if (preActiveCopy && !active0 && fg != null && fg.equals(preFgCopy)
                && prePlayingCopy.contains(fg) && !anySessionPlaying(app, by, fg)) {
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
                if (!canPause(mc)) continue;
                try {
                    mc.getTransportControls().pause();
                } catch (Throwable t) {
                    Dbg.w(TAG, "pause " + name(pkg) + ": " + t);
                }
                sentPkgs.add(pkg);
                playedPaused.add(pkg);
                targetPkgs.add(pkg);
                put(sent, pkg, mc);
            }
        }

        boolean quiet = waitQuiet(app, sentPkgs.isEmpty() ? 120L : 650L);

        // 2) 系统还在响：前台视频这类“会话报 STOPPED”的，对它补一次 pause
        if (!quiet && fg != null && !adoptOnly.contains(fg)) {
            if (weirdSessionsOf(fg)) {
                // 本地视频这类播放器：状态异常、不认 transport，按停后我们也恢复不了，
                // 宁可不碰，避免用户看视频时被冻在暂停态。
                Dbg.i(TAG, "GUARD pause skip local fg=" + name(fg) + " round=" + r);
            } else if (pauseSessionsOf(fg, sent, sentPkgs)) {
                targetPkgs.add(fg);
                Dbg.i(TAG, "GUARD pause fg=" + name(fg) + " sent=true round=" + r);
                quiet = waitQuiet(app, PAUSE_BUDGET_MS);
            }
        }

        // 3) 滑动抖音这类：pause 落在旧视频上，新视频又起播；刷新前台再补，最多 3 次
        if (!quiet) {
            int tries = 0;
            long retryUntil = now() + RETRY_BUDGET_MS;
            while (tries < RETRY_MAX && now() < retryUntil) {
                String f2 = foreground(app);
                if (f2 == null || skipPkg(app, f2) || adoptOnly.contains(f2)) f2 = preFgCopy;
                if (f2 == null || skipPkg(app, f2) || adoptOnly.contains(f2)) break;
                if (weirdSessionsOf(f2)) break;
                if (!pauseSessionsOf(f2, sent, sentPkgs)) break;
                tries++;
                targetPkgs.add(f2);
                Dbg.i(TAG, "GUARD pause retry fg=" + name(f2) + " n=" + tries + " round=" + r);
                quiet = waitQuiet(app, 700L);
                if (quiet) break;
            }
        }


        // 4) 确认：没有会话再报播放，并且要么系统安静、要么我们发过 pause 的会话已离开播放态
        List<MediaController> cur = MediaCtrl.sessions(app);
        Map<String, List<MediaController>> curBy = group(cur);
        long nowMs = System.currentTimeMillis();
        final boolean quietNow = !musicActive(app);
        int ok = 0;
        int fail = 0;
        StringBuilder detail = new StringBuilder();
        List<MediaGuardCore.Owned> added = new ArrayList<MediaGuardCore.Owned>();
        for (String pkg : targetPkgs) {
            boolean confirmed;
            if (adoptOnly.contains(pkg)) {
                confirmed = quietNow;
            } else {
                boolean playingNow = anySessionPlaying(curBy.get(pkg));
                List<MediaController> sentOf = sent.get(pkg);
                boolean settled = sentOf != null && allSettled(sentOf);
                confirmed = !playingNow && quietNow;
                // 只对“暂停前确实在会话里报播放”的应用，才允许用会话已暂停兜底；
                // 隐藏播放器（抖音会话恒 STOPPED）必须听到系统安静才算停住。
                if (!confirmed && !playingNow && playedPaused.contains(pkg) && settled) confirmed = true;
            }
            if (!confirmed) {
                fail++;
                if (detail.length() > 0) detail.append(',');
                detail.append(name(pkg)).append("=FAIL");
                continue;
            }
            MediaGuardCore.Fp fp = pickResumeFp(curBy.get(pkg), pkg);
            if (fp != null) {
                added.add(new MediaGuardCore.Owned(pkg, fp.position, fp.updated, nowMs, r));
            } else {
                added.add(new MediaGuardCore.Owned(pkg, 0L, MediaGuardCore.AUDIO_ONLY, nowMs, r));
            }
            ok++;
            if (detail.length() > 0) detail.append(',');
            detail.append(name(pkg)).append("=OK");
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
        if (!deliver && !added.isEmpty()) {
            Dbg.i(TAG, "GUARD pause round=" + r + " 已被结束，立即撤销 " + added.size());
            resumeRound(r, added, false);
        }

        Dbg.i(TAG, "GUARD pause sessions=" + describe(by) + " target=" + join(targetPkgs)
                + " sent=" + sentPkgs.size() + " round=" + r);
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

    private boolean pauseSessionsOf(String pkg, Map<String, List<MediaController>> sent, Set<String> sentPkgs) {
        List<MediaController> list;
        try {
            list = MediaCtrl.sessions(app);
        } catch (Throwable t) {
            return false;
        }
        boolean acted = false;
        for (MediaController mc : list) {
            if (!pkg.equals(pkgOf(mc))) continue;
            List<MediaController> already = sent.get(pkg);
            if (already != null && already.contains(mc)) continue;
            // 有些播放器（如系统视频）的会话状态是 null/非常规值、actions 也不全，
            // 但收到 pause 仍会停住；前台应用又在出声，就照发，确认交给声音收敛判断。
            try {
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

    private static boolean allSettled(List<MediaController> list) {
        if (list == null || list.isEmpty()) return false;
        for (MediaController mc : list) {
            PlaybackState ps = stateOf(mc);
            if (ps == null || !MediaGuardCore.pauseConfirmed(ps.getState())) return false;
        }
        return true;
    }

    private static MediaGuardCore.Fp pickResumeFp(List<MediaController> list, String pkg) {
        MediaGuardCore.Fp fallback = null;
        if (list == null) return null;
        for (MediaController mc : list) {
            if (!pkg.equals(pkgOf(mc))) continue;
            PlaybackState ps = stateOf(mc);
            if (ps == null) continue;
            MediaGuardCore.Fp fp = fpOf(mc, pkg);
            if (fp == null) continue;
            if (MediaGuardCore.pauseConfirmed(ps.getState()) && hasPlay(mc)) return fp;
            if (fallback == null && hasPlay(mc)) fallback = fp;
        }
        return fallback;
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
                sb.append(ps == null ? '?' : ps.getState());
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- 恢复

    private void resumeRound(int r, List<MediaGuardCore.Owned> entries, boolean wait) {
        if (entries == null || entries.isEmpty()) return;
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
            for (int i = 0; i < 5; i++) {
                boolean missing = false;
                for (MediaGuardCore.Owned o : entries) {
                    if (o == null || o.pkg == null) continue;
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
            List<MediaController> pkgSessions = by.get(o.pkg);
            if (anySessionPlaying(pkgSessions)) {
                skipped.add(o.pkg);
                Dbg.i(TAG, "GUARD resume skip (已经在自己播放) " + name(o.pkg) + " round=" + r);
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
            if (target == null && !ambiguous && cands.size() == 1) {
                target = cands.get(0);
                Dbg.i(TAG, "GUARD resume relaxed " + name(o.pkg) + " round=" + r);
            }
            // 本地视频这类播放器：会话 state=null、actions 不含 PLAY，但就是它被我们按停的；
            // 名册里是 AUDIO_ONLY 且该包只剩一个会话时，直接对它发 play。
            if (target == null && !ambiguous && cands.isEmpty() && pkgSessions != null
                    && pkgSessions.size() == 1 && o.updated == MediaGuardCore.AUDIO_ONLY) {
                target = pkgSessions.get(0);
                Dbg.i(TAG, "GUARD resume relaxed-stale " + name(o.pkg) + " round=" + r);
            }
            if (target == null) {
                skipped.add(o.pkg);
                Dbg.i(TAG, "GUARD resume skip (已被改动/会话已消失) " + name(o.pkg) + " round=" + r);
                continue;
            }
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
            if (!active || round == r) {
                owned.clear();
                persistLocked();
            }
        }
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
