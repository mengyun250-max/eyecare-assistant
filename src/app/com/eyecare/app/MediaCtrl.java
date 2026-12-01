package com.eyecare.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.view.KeyEvent;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 休息时暂停目标应用，休息结束只恢复「我们确实按停过、且此刻仍然停着」的那些。
 *
 * 设计文档 3.3~3.6 的落地版：
 *  - 唯一真相源是 dumpsys audio 里按 piid 的 state:started 轨道；
 *  - 每轮最多一个 keyTarget：没有正在播放的 controller、但持有媒体键的包；
 *  - keyTarget 先发一次媒体键，其余目标只走各自的 MediaController；
 *  - 不再要求全局独占，也不再对每个包尝试媒体键；
 *  - 恢复时 keyTarget 先走一次 PLAY，其余恢复暂停时保存的 controller；
 *  - 每一步之后等待读数稳定（连续两次一致），不靠“发完键立刻读一次”。
 */
public class MediaCtrl {
    static final String TAG = "eyecare-media";

    private static final long WATCH_MS = 1500L;
    private static final long TAIL_MS = 2500L;
    private static final long POLL_MS = 250L;
    private static final long P1_MS = 1200L;
    private static final long P3_MS = 4000L;
    /** 阶段2 等媒体键从「已处理目标」迁移到真正无 controller 的目标的有界窗口。 */
    private static final long KEY_WAIT_MS = 1200L;
    /** 恢复：一次性发完 play 后，用单一观测者在有界窗口内确认（不再用瞬时音量）。 */
    private static final long RESUME_DEADLINE_MS = 2500L;
    private static final long RESUME_KEY_MS = 2500L;
    private static final long REPRESS_COOLDOWN_MS = 3000L;
    private static final int MAX_REPRESS = 2;
    private static final int MAX_TOGGLES = 3;

    private static MediaCtrl inst;

    private volatile Context ctx;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "eyecare-media-io");
            t.setDaemon(true);
            return t;
        }
    });
    /** 只并行处理互不依赖的 controller 目标；媒体键始终只在 io 线程单发。 */
    private final ExecutorService workers = Executors.newFixedThreadPool(3, new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "eyecare-media-par");
            t.setDaemon(true);
            return t;
        }
    });
    private final Object L = new Object();
    private final Map<String, PkgState> states = new LinkedHashMap<String, PkgState>();
    private final Set<String> owned = new LinkedHashSet<String>();
    private final AtomicBoolean watchQueued = new AtomicBoolean(false);

    private volatile boolean running;
    private volatile int gen;
    private volatile String fgPkg = "";
    private volatile boolean allowSelf;
    /** 本轮最多一个“没有 controller、但持有媒体键”的目标。 */
    private volatile String keyPkg = "";
    private volatile long until;
    /** 兼容模式（PARTIAL）：controller 优先；受控前台媒体键只做兜底。 */
    private volatile boolean compat;
    private volatile boolean compatFgSafe;
    private volatile String compatKeyPkg = "";
    private volatile boolean compatKeyPaused;
    private volatile boolean compatKeyAttempted;

    private static final Object HINT_L = new Object();
    private static long lastHintAt;

    static boolean isActive() {
        return get().running;
    }

    static synchronized MediaCtrl get() {
        if (inst == null) inst = new MediaCtrl();
        return inst;
    }

    /**
     * 运行时按能力分三路：
     *  - FULL：保持原有 begin() 语义（audio + controller + 唯一 keyTarget）；
     *  - PARTIAL：仅在用户开启兼容模式时走 beginCompat()，只动通知栏控制器；
     *  - NONE：不暂停、不发键，每轮最多提示一次。
     */
    static void start(Context c, String fg, int breakSec) {
        start(c, fg, breakSec, null);
    }

    static void start(Context c, String fg, int breakSec, Foreground.Snap fgSnap) {
        if (c == null) return;
        MediaCapability.Result cap = MediaCapability.peek();
        boolean capFresh = cap != null && !MediaCapability.isStale(cap);
        if (capFresh && cap.level != MediaCapability.Level.FULL) {
            get().startNonFull(c, fg, breakSec, cap, fgSnap);
            return;
        }
        if (DeviceCapabilities.shellReady()) {
            get().begin(c, fg, breakSec, false);
            return;
        }
        get().startNonFull(c, fg, breakSec, cap, fgSnap);
    }

    private void startNonFull(Context c, String fg, int sec, MediaCapability.Result cap,
            Foreground.Snap fgSnap) {
        // 检测结果明确为 NONE 时不动作（哪怕以前开过兼容模式）：NONE 的语义就是两条
        // 通道都不可用，此时只提示、不暂停、不发键。缓存过期时不据此拦截，避免刚授完
        // 权限的第一次休息被旧结果挡住。
        if (cap != null && !MediaCapability.isStale(cap)
                && cap.level == MediaCapability.Level.NONE) {
            hintUnavailable(c, cap.reason);
            return;
        }
        // 没有 Shizuku 时，只要通知监听可用就走通知控制。
        // 这条路径是本应用默认的媒体暂停方式，不再要求用户先找“兼容模式”开关。
        boolean listener = canRead(c);
        if (listener) {
            beginCompat(c, fg, sec, fgSnap);
            return;
        }
        String why = cap != null && cap.level == MediaCapability.Level.NONE
                && cap.reason.length() > 0
                ? cap.reason : "无 Shell，通知使用权未开启";
        hintUnavailable(c, why);
    }

    /** 仅测试包使用：允许把本应用自己的 MediaSession 当成暂停目标。 */
    static void startForTest(Context c, String fg, int breakSec) {
        get().begin(c, fg, breakSec, true);
    }

    static void stop() {
        get().end();
    }

    private void begin(Context c, String fg, int sec, boolean test) {
        if (c == null) return;
        if (running) end();
        Dbg.init(c);
        Context app = c.getApplicationContext();
        ctx = app != null ? app : c;
        synchronized (L) {
            gen++;
            running = true;
            compat = false;
            fgPkg = fg == null ? "" : fg;
            allowSelf = test;
            keyPkg = "";
            until = System.currentTimeMillis() + Math.max(5, sec) * 1000L + TAIL_MS;
            states.clear();
            owned.clear();
        }
        final int g = gen;
        Dbg.i(TAG, "start fg=" + fgPkg + " break=" + sec + "s test=" + test);
        io.execute(new Runnable() {
            @Override
            public void run() {
                pauseTask(g);
            }
        });
        h.postDelayed(watch, WATCH_MS);
    }

    /**
     * PARTIAL 兼容模式：只遍历通知栏可见、且此刻正在播放的 controller。
     * 不使用 dumpsys、不发全局媒体键、不猜测 keyTarget；controller 消失就记失败。
     */
    private void beginCompat(Context c, String fg, int sec, Foreground.Snap fgSnap) {
        if (c == null) return;
        if (running) end();
        Dbg.init(c);
        Context app = c.getApplicationContext();
        ctx = app != null ? app : c;
        final boolean fgSafe = fgSnap != null && fgSnap.eligible
                && (fgSnap.src == Foreground.Src.A11Y_TOP
                    || fgSnap.src == Foreground.Src.A11Y_EVENT)
                && !fgSnap.multi && !fgSnap.floating && !fgSnap.pip
                && !fgSnap.obscured && fg != null && fg.equals(fgSnap.pkg);
        synchronized (L) {
            gen++;
            running = true;
            compat = true;
            compatFgSafe = fgSafe;
            compatKeyPkg = "";
            compatKeyPaused = false;
            compatKeyAttempted = false;
            fgPkg = fg == null ? "" : fg;
            allowSelf = false;
            keyPkg = "";
            until = System.currentTimeMillis() + Math.max(5, sec) * 1000L + TAIL_MS;
            states.clear();
            owned.clear();
        }
        final int g = gen;
        Dbg.i(TAG, "start PARTIAL（compat=controller-first）fg=" + shortPkg(fgPkg)
                + " safe=" + fgSafe + " break=" + sec + "s");
        io.execute(new Runnable() {
            @Override
            public void run() {
                compatPauseTask(g);
            }
        });
        h.postDelayed(watch, WATCH_MS);
    }

    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            if (System.currentTimeMillis() > until) {
                Dbg.w(TAG, "watch timeout -> self end");
                end();
                return;
            }
            if (compat) {
                // 兼容模式没有 audio/flinger 可读，不做每 1.5s 巡检；只等休息结束。
                h.postDelayed(this, WATCH_MS);
                return;
            }
            if (watchQueued.compareAndSet(false, true)) {
                final int g = gen;
                io.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            watchTask(g);
                        } finally {
                            watchQueued.set(false);
                        }
                    }
                });
            }
            h.postDelayed(this, WATCH_MS);
        }
    };

    /**
     * 冷启动/刚安装后，UID→包名索引可能正在后台构建：此时 dumpsys audio 的轨道
     * 全是 unresolved，会被误判成“没有可暂停的包”（首轮不暂停）。只在出现
     * unresolved 时等索引就绪（≤1.5s）再重读一次；正常轮次零额外开销。
     */
    private static ShellAudio.Snapshot snapshotMapped(Context c) {
        ShellAudio.Snapshot sn = ShellAudio.snapshot(c);
        if (sn == null || !sn.ok || sn.unresolved <= 0) return sn;
        for (int i = 0; i < 6; i++) {
            if (DeviceCapabilities.uidMapReady()) break;
            sleep(POLL_MS);
        }
        if (!DeviceCapabilities.uidMapReady()) return sn;
        ShellAudio.Snapshot again = ShellAudio.snapshot(c);
        return again == null || !again.ok ? sn : again;
    }

    private void pauseTask(final int g) {
        final Context c = ctx;
        if (c == null) return;
        final String fg;
        final boolean self;
        synchronized (L) {
            if (!running || g != gen) return;
            fg = fgPkg;
            self = allowSelf;
        }

        final ShellAudio.Snapshot snap = snapshotMapped(c);
        if (snap == null || !snap.ok) {
            Dbg.w(TAG, "PAUSE: 读不到 dumpsys audio 或格式不可用（"
                    + (snap == null ? "null" : snap.detail) + "），本轮不动");
            Dbg.w(TAG, "CAPS " + DeviceCapabilities.describe());
            return;
        }
        Dbg.i(TAG, "CAPS " + DeviceCapabilities.describe() + " | audio=" + snap.detail);
        final Map<String, PlaybackProbe.Info> probes = PlaybackProbe.snapshot(c, snap);
        final List<String> targets = new ArrayList<String>();
        final StringBuilder names = new StringBuilder();
        // 480：静音播放目标（MUTED）的置信门需要媒体键归属，提前读一次；后面复用。
        final ShellAudio.MediaButton mbInfo = ShellAudio.mediaButton(c);
        final String mb = mbInfo.ok ? mbInfo.pkg : null;
        int mutedCount = 0;
        synchronized (L) {
            if (!running || g != gen) return;
            for (Map.Entry<String, Map<String, String>> e : snap.states.entrySet()) {
                String pkg = e.getKey();
                if (pkg == null || pkg.isEmpty() || pkg.startsWith("#uid:")) continue;
                if (!self && pkg.equals(c.getPackageName())) continue;
                if (systemPkg(pkg)) continue;
                Map<String, String> m = e.getValue();
                Set<String> started = startedOf(m);
                PlaybackProbe.Info pi = probes.get(pkg);
                Dbg.i(TAG, "PROBE pkg=" + shortPkg(pkg) + " state="
                        + (pi == null ? "null" : pi.state)
                        + " " + (pi == null ? "" : pi.detail));
                if (pi == null || pi.state == PlaybackProbe.State.SILENT
                        || pi.state == PlaybackProbe.State.STOPPED) {
                    continue;
                }
                List<MediaController> ctrls = controllers(c, pkg);
                if (pi.state == PlaybackProbe.State.UNKNOWN) {
                    // 番茄小说等 fast track 没有音量列，probe 只能是 UNKNOWN；但它的
                    // MediaSession 可能是 PLAYING。只要确有正在播放的 controller，
                    // 就按 controller 处理，不能因为 probe 未知而提前跳过。
                    if (!hasPlayingController(ctrls)) {
                        Dbg.w(TAG, "[" + shortPkg(pkg) + "] PAUSE skip (probe unknown, no playing controller)");
                        continue;
                    }
                    Dbg.i(TAG, "[" + shortPkg(pkg) + "] PAUSE include UNKNOWN with playing controller");
                } else {
                    if (started.isEmpty() && !pi.isPlaying()) continue;
                    if (pi.state == PlaybackProbe.State.MUTED
                            && !pkg.equals(fg)
                            && ctrls.isEmpty()
                            && (mb == null || !pkg.equals(mb))) {
                        // 静音 + 非前台 + 无任何会话/键：无法确认是媒体消费，宁可不碰。
                        Dbg.i(TAG, "[" + shortPkg(pkg) + "] MUTED skip (not fg/no session/no key)");
                        continue;
                    }
                }
                PkgState st = state(pkg);
                st.baseline = started.size();
                st.baselineTracks = new LinkedHashSet<String>(started);
                st.phase = "PAUSING";
                st.ctrls.clear();
                st.ctrls.addAll(ctrls);
                targets.add(pkg);
                if (pi.state == PlaybackProbe.State.MUTED) mutedCount++;
                if (names.length() > 0) names.append(',');
                names.append(shortPkg(pkg));
            }
            keyPkg = "";
        }
        if (targets.isEmpty()) {
            Dbg.i(TAG, "pause: 本次没有需要处理的播放中媒体包，不动");
            return;
        }
        if (!mbInfo.ok) {
            Dbg.w(TAG, "PAUSE: media_session 读不到媒体键归属，本轮不发媒体键");
        }

        // 先选“初始就有媒体键、但没有 controller”的唯一 keyTarget。key 先发，
        // 避免它排在一串 controller 后面；之后 controller 并行停。
        String kp = "";
        synchronized (L) {
            for (String pkg : targets) {
                PkgState st = states.get(pkg);
                PlaybackProbe.Info pi = probes.get(pkg);
                if (st != null && pi != null && pi.isPlaying()
                        && !hasLiveCtrl(st.ctrls) && mb != null && pkg.equals(mb)) {
                    kp = pkg;
                    break;
                }
            }
            keyPkg = kp;
        }
        Dbg.i(TAG, "PAUSE targets=" + targets.size()
                + " muted=" + mutedCount
                + " fg=" + shortPkg(fg) + " pkgs=" + names
                + " key=" + (kp.isEmpty() ? "none" : shortPkg(kp)));

        Set<String> done = new LinkedHashSet<String>();
        if (!kp.isEmpty()) {
            runPauseLadder(c, g, kp, false, true);
            done.add(kp);
        }

        // controller 目标并行停；每个目标仍各自做 P1 -> 一次幂等重试，
        // 不共享 keyPkg，也不会从这里发媒体键。
        List<String> ctrlTargets = new ArrayList<String>();
        for (String pkg : targets) {
            if (pkg.equals(kp)) continue;
            PkgState st;
            synchronized (L) {
                st = states.get(pkg);
            }
            if (st != null && hasLiveCtrl(st.ctrls)) ctrlTargets.add(pkg);
        }
        List<Future<?>> futures = new ArrayList<Future<?>>();
        for (final String pkg : ctrlTargets) {
            futures.add(workers.submit(new Runnable() {
                @Override public void run() { runPauseLadder(c, g, pkg, false, false); }
            }));
        }
        for (int i = 0; i < futures.size(); i++) {
            try {
                futures.get(i).get(6, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception e) {
                Dbg.w(TAG, "PAUSE parallel wait: " + e);
            }
        }
        done.addAll(ctrlTargets);

        // 阶段2：对「开始时没有 live controller、还未处理」的目标刷新一次。
        // 场景 A（原有）：controller 停完后，媒体键可能让给某个无 controller 目标。
        // 场景 B（470 漏停）：目标开始时 audible 但没有 controller；其它 controller
        // 停完后它才变成可枚举/可控。旧实现沿用的还是开始时的空 ctrls，直接记
        // FAILED（2026-11-22 15:12:57 aweme）。刷新后先走 controller；仍无 controller
        // 且持有媒体键时，才补发本轮唯一一次键。
        List<String> left = new ArrayList<String>();
        for (String pkg : targets) {
            if (!done.contains(pkg)) left.add(pkg);
        }
        if (!left.isEmpty()) {
            Dbg.i(TAG, "PAUSE 阶段2 刷新未处理目标 left=" + left.size() + " pkgs=" + left);
            ShellAudio.Snapshot late = ShellAudio.snapshot(c);
            Map<String, PlaybackProbe.Info> lateProbes =
                    late == null || !late.ok ? null : PlaybackProbe.snapshot(c, late);
            if (late == null || !late.ok) {
                Dbg.w(TAG, "PAUSE: 阶段2 重读 audio 失败（"
                        + (late == null ? "null" : late.detail) + "），剩余目标不再动作");
            } else {
                List<String> ctrl2 = new ArrayList<String>();
                for (String pkg : left) {
                    if (!alive(g)) return;
                    PlaybackProbe.Info pi = lateProbes == null ? null : lateProbes.get(pkg);
                    if (pi == null || !pi.isPlaying()) {
                        // 刷新后已经不播（别的 controller 暂停时顺带停了，或用户自己
                        // 在休息中暂停）：不动作、不记 owned，避免结束时误播。
                        synchronized (L) {
                            PkgState st = state(pkg);
                            if ("PAUSING".equals(st.phase)) {
                                st.phase = "IDLE";
                                st.pauseStep = "P0";
                            }
                        }
                        done.add(pkg);
                        Dbg.i(TAG, "[" + shortPkg(pkg) + "] PAUSE 阶段2: 已不再播放，不动作（不记 owned）");
                        continue;
                    }
                    List<MediaController> fresh = controllers(c, pkg);
                    synchronized (L) {
                        PkgState st = state(pkg);
                        st.ctrls.clear();
                        st.ctrls.addAll(fresh);
                    }
                    if (hasLiveCtrl(fresh)) {
                        ctrl2.add(pkg);
                    } else {
                        Dbg.i(TAG, "[" + shortPkg(pkg) + "] PAUSE 阶段2: 刷新后仍无 live controller");
                        // 477：会话存在、音频在响，但 controller 不是 live（state STOPPED/PAUSED）。
                        // 此时媒体键又不在本包手里，唯一可试的是对它自己的 controller 发一次
                        // pause（只一次，不重试；2026-11-23 14:24 单次 pause 曾停住一条轨）。
                        if (!fresh.isEmpty()) {
                            int sent = 0;
                            for (MediaController mc : fresh) {
                                if (pause(mc)) sent++;
                            }
                            if (sent > 0) {
                                Dbg.i(TAG, "[" + shortPkg(pkg) + "] PAUSE 阶段2 非 live 尝试 pause ctrls=" + sent);
                                ProbeWait w = waitProbe(c, pkg, P1_MS, false, g);
                                if (w != null && w.ok) {
                                    PkgState st2;
                                    synchronized (L) {
                                        st2 = state(pkg);
                                    }
                                    markStopResult(pkg, g, "P1c", st2.baseline, w);
                                    done.add(pkg);
                                } else {
                                    Dbg.w(TAG, "[" + shortPkg(pkg) + "] PAUSE 阶段2 非 live pause 未停 after="
                                            + (w == null || w.info == null ? -1 : w.info.started)
                                            + " active=" + activeOf(w)
                                            + " settle=" + waitMs(w) + "ms");
                                }
                            }
                        }
                    }
                }
                // controller 目标仍只走 controller，并行停；与阶段 1 的语义一致。
                List<Future<?>> f2 = new ArrayList<Future<?>>();
                for (final String pkg : ctrl2) {
                    f2.add(workers.submit(new Runnable() {
                        @Override public void run() {
                            runPauseLadder(c, g, pkg, false, false);
                        }
                    }));
                }
                for (int i = 0; i < f2.size(); i++) {
                    try {
                        f2.get(i).get(6, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Exception e) {
                        Dbg.w(TAG, "PAUSE 阶段2 parallel wait: " + e);
                    }
                }
                done.addAll(ctrl2);

                // 媒体键每轮最多一次：只有初始没有 keyTarget、目标此刻仍 audible、
                // 刷新后确实没有 live controller 时才补选。controller 停完后媒体键
                // 可能还要几百毫秒才从「已暂停的目标」迁移过来（2026-11-22 15:37
                // 只重读一次，120ms 就判 FAILED），这里改为有界等待后再补选。
                if (kp.isEmpty()) {
                    String kp2 = waitKeySlot(c, g, done);
                    if (!kp2.isEmpty()) {
                        synchronized (L) {
                            keyPkg = kp2;
                        }
                        Dbg.i(TAG, "PAUSE 阶段2 补选 key=" + shortPkg(kp2));
                        runPauseLadder(c, g, kp2, false, true);
                        done.add(kp2);
                    }
                }
            }
        }

        // 剩下的 audible 包没有 controller，也没有拿到唯一媒体键槽。
        // 489：直播、游戏内音频这类目标在系统层没有会话/媒体键/通知动作，无法真正
        // 暂停；对它们做一次 STREAM_MUSIC 静音兜底（每个休息周期最多一次），
        // 休息结束后统一恢复。只有静音也失败时才安全失败。
        ShellAudio.Snapshot fin = null;
        PlaybackProbe.Flinger finFl = null;
        boolean finLoaded = false;
        for (String pkg : targets) {
            if (!alive(g)) return;
            if (done.contains(pkg)) continue;
            PkgState st;
            synchronized (L) {
                st = states.get(pkg);
            }
            boolean noCtrl = st == null || st.ctrls.isEmpty();
            if (noCtrl && !pkg.equals(keyPkg)) {
                if (!finLoaded) {
                    fin = ShellAudio.snapshot(c);
                    finFl = PlaybackProbe.flingerRead();
                    finLoaded = true;
                }
                PlaybackProbe.Info pi = fin == null || !fin.ok ? null
                        : PlaybackProbe.probeWithFlinger(pkg, fin, finFl);
                if (pi == null || !pi.isPlaying()) {
                    Dbg.i(TAG, "[" + shortPkg(pkg) + "] PAUSE 阶段3: 已不再播放，不动作");
                    done.add(pkg);
                    continue;
                }
                if (tryNotifTransport(c, pkg, true)) {
                    ProbeWait wn = waitProbe(c, pkg, P1_MS, false, g);
                    if (wn != null && wn.ok) {
                        markStopResult(pkg, g, "N1", st == null ? 0 : st.baseline, wn);
                        done.add(pkg);
                        continue;
                    }
                }
            }
            Dbg.w(TAG, "[" + shortPkg(pkg) + "] PAUSE FAILED (no live controller and no media key slot)");
            markFailed(pkg, g, st == null ? 0 : st.baseline,
                    startedOf(snap.statesOf(pkg)));
        }
    }

    /** 488：媒体键尝试的三种结果；只有 CONFIRMED 代表音频真的停了。 */
    private enum KeyAttempt { NOT_SENT, SENT_NO_EFFECT, CONFIRMED }

    private void runPauseLadder(Context c, int g, String pkg, boolean repress, boolean allowKey) {
        if (!alive(g)) return;
        final ShellAudio.Snapshot first = ShellAudio.snapshot(c);
        if (first == null || !first.ok) {
            Dbg.w(TAG, "[" + shortPkg(pkg) + "] PAUSE read failed before step（"
                    + (first == null ? "null" : first.detail) + "）");
            return;
        }
        PlaybackProbe.Info pi = PlaybackProbe.probe(c, pkg, first);
        if (pi == null || pi.state == PlaybackProbe.State.SILENT
                || pi.state == PlaybackProbe.State.STOPPED) {
            synchronized (L) {
                PkgState st = state(pkg);
                st.phase = repress ? "PAUSED" : "IDLE";
                st.pauseStep = repress ? "G0" : "P0";
            }
            Dbg.i(TAG, "[" + shortPkg(pkg) + "] PAUSE step=" + (repress ? "G0" : "P0")
                    + " already silent, " + (repress ? "keep owned" : "not owned"));
            return;
        }
        Set<String> baselineTracks;
        synchronized (L) {
            PkgState st = state(pkg);
            baselineTracks = new LinkedHashSet<String>(st.baselineTracks);
        }
        if (baselineTracks.isEmpty()) baselineTracks = startedOf(first.statesOf(pkg));
        final int baseline = baselineTracks.size();
        final String prefix = "[" + shortPkg(pkg) + "] PAUSE" + (repress ? " repress" : "");

        // 只走 controller；本轮不是 keyTarget 的包绝不再发媒体键。
        List<MediaController> cs;
        synchronized (L) {
            PkgState st = state(pkg);
            cs = new ArrayList<MediaController>(st.ctrls);
        }
        int live = 0;
        for (MediaController mc : cs) {
            if (isLive(mc)) live++;
        }
        if (pi.state == PlaybackProbe.State.UNKNOWN && cs.isEmpty()) {
            Dbg.w(TAG, "[" + shortPkg(pkg) + "] PAUSE skip (probe unknown, no controller)");
            return;
        }

        // 488：媒体键、controller、通知动作各最多一次，只有探测确认停了才结束。
        // 键仍按 474 的 key-first 发；但“发送”不等于“生效”，键失败后仍要走清扫。
        StringBuilder channels = new StringBuilder();
        if (allowKey && pkg.equals(keyPkg) && live == 0) {
            Dbg.i(TAG, prefix + " step=K1 key-first (ctrls=" + cs.size() + ")");
            KeyAttempt ka = tryMediaKey(c, g, pkg, baseline, prefix + " step=P3");
            if (ka == KeyAttempt.CONFIRMED) return;
            channels.append("K1=")
                    .append(ka == KeyAttempt.SENT_NO_EFFECT ? "sent_no_effect" : "not_sent");
        } else {
            channels.append("K1=skip");
        }
        if (!alive(g)) return;

        // 残轨清扫：对目标全部 controller 各发一次 pause（含 state=null 的
        // 第二会话），但不再重试：重试对部分 App 会把已停的轨道重新 start。
        int sent = 0;
        for (MediaController mc : cs) {
            if (pause(mc)) sent++;
        }
        if (sent > 0) {
            if (pi.state == PlaybackProbe.State.UNKNOWN) {
                sleep(350L);
                if (allControllersPaused(cs)) {
                    markStopResult(pkg, g, "P1u", baseline, controllerPausedProbe());
                    return;
                }
            }
            ProbeWait w = waitProbe(c, pkg, P1_MS, false, g);
            if (w != null && w.ok) {
                markStopResult(pkg, g, "P1", baseline, w);
                return;
            }
            if (pi.state == PlaybackProbe.State.UNKNOWN && allControllersPaused(cs)) {
                markStopResult(pkg, g, "P1u", baseline, controllerPausedProbe());
                return;
            }
            channels.append(",P1=sent_no_effect");
            Dbg.w(TAG, prefix + " step=P1 ctrls=" + cs.size() + " live=" + live
                    + " after=" + activeOf(w) + " settle=" + waitMs(w)
                    + " mb=" + mediaButtonDesc(c)
                    + " ctrls=" + describeControllers(cs)
                    + " -> no retry");
        } else {
            channels.append(",P1=no_controller");
            Dbg.i(TAG, prefix + " step=P1 skip (no controller)");
        }
        if (!alive(g)) return;

        // 通用兜底：会话 pause 已送达但 App 没有真的停（实测番茄的 MediaSession
        // 回调与 AudioTrack 不同步）。点它自己通知栏里的暂停动作，再按同一判据重测。
        // 正常路径 P1 已成功，根本不会走到这里。
        if (tryNotifTransport(c, pkg, true)) {
            if (pi.state == PlaybackProbe.State.UNKNOWN) {
                sleep(350L);
                if (allControllersPaused(cs)) {
                    markStopResult(pkg, g, "N1u", baseline, controllerPausedProbe());
                    return;
                }
            }
            ProbeWait wn = waitProbe(c, pkg, P1_MS, false, g);
            if (wn != null && wn.ok) {
                markStopResult(pkg, g, "N1", baseline, wn);
                return;
            }
            if (pi.state == PlaybackProbe.State.UNKNOWN && allControllersPaused(cs)) {
                markStopResult(pkg, g, "N1u", baseline, controllerPausedProbe());
                return;
            }
            channels.append(",N1=clicked_no_effect");
            Dbg.w(TAG, prefix + " step=N1 after=" + activeOf(wn)
                    + " settle=" + waitMs(wn) + "ms");
        } else {
            channels.append(",N1=no_action");
        }

        // 488：键、controller、通知动作都试过仍没停；不再补发第二次键。
        Dbg.w(TAG, prefix + " FAILED channels=" + channels);
        markFailed(pkg, g, "P1", baseline, startedNow(c, pkg));
    }

    /**
     * 通用兜底通道：点目标 App 自己通知栏上的暂停/播放动作。
     *
     * 有些 App 的 MediaSession 回调不落到实际音频（实测番茄某次 pause 已送达
     * TransportController，但 AudioTrack 22 秒后才停），这时 controller 路径的
     * 成功/失败都不能代表真实状态；通知动作是 App 自己的 UI 路径，与伪造
     * transport 不同源，可以作为最后一级兜底。每次只点一个动作，点完由调用方
     * 用 waitProbe 重测，不在这里循环重试。
     */
    private static boolean tryNotifTransport(Context c, String pkg, boolean pause) {
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            StatusBarNotification[] arr = nm.getActiveNotifications();
            if (arr == null) return false;
            for (StatusBarNotification sbn : arr) {
                if (sbn == null || !pkg.equals(sbn.getPackageName())) continue;
                Notification n = sbn.getNotification();
                if (n == null || n.actions == null) continue;
                for (Notification.Action a : n.actions) {
                    if (a == null || a.actionIntent == null || a.title == null) continue;
                    String t = a.title.toString().trim().toLowerCase();
                    boolean hit = pause
                            ? (t.contains("暂停") || t.contains("pause"))
                            : (t.contains("播放") || t.contains("继续")
                                    || t.contains("play") || t.contains("resume"));
                    if (!hit) continue;
                    a.actionIntent.send();
                    Dbg.i(TAG, "[" + shortPkg(pkg) + "] " + (pause ? "PAUSE" : "RESUME")
                            + " 通知动作 \"" + a.title + "\"");
                    return true;
                }
            }
        } catch (Throwable e) {
            Dbg.w(TAG, "[notif] " + shortPkg(pkg) + " 通知动作不可用: " + e);
        }
        return false;
    }

    /**
     * 阶段2 的媒体键槽等待：controller 停完后，媒体键可能还挂在「已处理」的目标上，
     * 过几百毫秒才迁移到真正无 controller 的目标（实测 read 停后 0.3~0.7s 让给抖音；
     * 15:37 只重读一次，120ms 就判 FAILED）。这里只做有界轮询，不发任何键；只有当键
     * 迁移到「本轮未处理 + 仍 audible + 无 live controller」的目标时才返回它，由调用方
     * 复用本轮唯一的一次键。非本轮目标、owner 已有 live controller、owner 已静音时都
     * 立即放弃，不扩大动作面。
     */
    private String waitKeySlot(Context c, int g, Set<String> done) {
        long start = System.currentTimeMillis();
        int tries = 0;
        String pending = null;
        while (alive(g) && System.currentTimeMillis() - start < KEY_WAIT_MS) {
            tries++;
            ShellAudio.MediaButton mbi = ShellAudio.mediaButton(c);
            if (!mbi.ok) {
                Dbg.w(TAG, "PAUSE 阶段2 键槽: media_session 读不到，停止等待");
                return "";
            }
            String mb = mbi.pkg;
            if (mb == null || mb.isEmpty()) {
                if (tries == 1) {
                    Dbg.i(TAG, "PAUSE 阶段2 键槽: 当前无媒体键归属，继续等");
                }
            } else if (done.contains(mb)) {
                if (!mb.equals(pending)) {
                    pending = mb;
                    Dbg.i(TAG, "PAUSE 阶段2 键槽: 仍挂在已处理目标 " + shortPkg(mb)
                            + "，等待迁移");
                }
            } else {
                PkgState st;
                synchronized (L) {
                    st = states.get(mb);
                }
                if (st == null) {
                    Dbg.i(TAG, "PAUSE 阶段2 键槽: 媒体键属于非本轮目标 " + shortPkg(mb)
                            + "，不补发");
                    return "";
                }
                if (hasLiveCtrl(st.ctrls)) {
                    Dbg.i(TAG, "PAUSE 阶段2 键槽: " + shortPkg(mb)
                            + " 已有 live controller，不补键");
                    return "";
                }
                ShellAudio.Snapshot ks = ShellAudio.snapshot(c);
                PlaybackProbe.Info kpi = ks != null && ks.ok
                        ? PlaybackProbe.probe(c, mb, ks) : null;
                if (kpi != null && kpi.isPlaying()) {
                    Dbg.i(TAG, "PAUSE 阶段2 键槽: 迁移到 " + shortPkg(mb)
                            + "（try " + tries + "）");
                    return mb;
                }
                Dbg.i(TAG, "PAUSE 阶段2 键槽: " + shortPkg(mb) + " 已不再播放，不发键");
                return "";
            }
            long spent = System.currentTimeMillis() - start;
            if (spent >= KEY_WAIT_MS) break;
            sleep(Math.min(POLL_MS, KEY_WAIT_MS - spent));
        }
        Dbg.i(TAG, "PAUSE 阶段2 键槽: 等待 " + (System.currentTimeMillis() - start)
                + "ms 未迁移（tries=" + tries + "），不补发");
        return "";
    }

    /** 474 诊断：当前媒体键归属，读不到返回 ?。仅失败路径调用。 */
    private static String mediaButtonDesc(Context c) {
        ShellAudio.MediaButton mb = ShellAudio.mediaButton(c);
        if (mb == null || !mb.ok) return "?";
        return mb.pkg == null ? "null" : shortPkg(mb.pkg);
    }

    /** 474 诊断：目标各 controller 的包名与 playbackState（null 用 null）。 */
    private static String describeControllers(List<MediaController> cs) {
        if (cs == null || cs.isEmpty()) return "[]";
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < cs.size(); i++) {
            MediaController mc = cs.get(i);
            if (i > 0) b.append(',');
            PlaybackState ps = mc.getPlaybackState();
            b.append(shortPkg(mc.getPackageName())).append(':')
                    .append(ps == null ? "null" : String.valueOf(ps.getState()));
        }
        return b.append(']').toString();
    }

    /**
     * 应用内直发媒体键：实测抖音停声 0.18~0.26s，网络/进程代价远小于 Shz.exec。
     * 仍然要求媒体键会话属于目标，避免把 PAUSE 发到别的应用。
     *
     * 488：区分“没发出去”和“发了但没生效”。后者不再直接记 FAILED，而是
     * 返回 SENT_NO_EFFECT，让调用方继续走一次 controller 清扫；键每轮仍只发一次。
     */
    private KeyAttempt tryMediaKey(Context c, int g, String pkg, int baseline, String prefix) {
        // 不再要求全局独占。媒体键只发给当前持有媒体键会话的包；
        // 发送前重读一次，避免读/发之间媒体键漂移。
        ShellAudio.MediaButton mbi = ShellAudio.mediaButton(c);
        if (!mbi.ok) {
            Dbg.w(TAG, prefix + " skip (media_session unreadable)");
            return KeyAttempt.NOT_SENT;
        }
        String mb = mbi.pkg;
        if (!pkg.equals(mb)) {
            Dbg.i(TAG, prefix + " skip (mediaButton=" + shortPkg(mb) + ")");
            return KeyAttempt.NOT_SENT;
        }
        if (!markToggleSend(pkg)) {
            Dbg.i(TAG, prefix + " skip (toggle quota/cooldown)");
            return KeyAttempt.NOT_SENT;
        }
        boolean sent = sendMediaKey(c, KeyEvent.KEYCODE_MEDIA_PAUSE);
        if (!sent) {
            Dbg.w(TAG, prefix + " send failed");
            return KeyAttempt.NOT_SENT;
        }
        ProbeWait w = waitProbe(c, pkg, P3_MS, false, g);
        if (w != null && w.ok) {
            markStopResult(pkg, g, "P3", baseline, w);
            return KeyAttempt.CONFIRMED;
        }
        Dbg.w(TAG, prefix + " sent but no effect after=" + activeOf(w)
                + " settle=" + waitMs(w) + "ms");
        return KeyAttempt.SENT_NO_EFFECT;
    }

    private boolean sendMediaKey(Context c, int keyCode) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
            Dbg.i(TAG, "sendMediaKey " + (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ? "PLAY" : "PAUSE"));
            return true;
        } catch (Throwable t) {
            Dbg.w(TAG, "sendMediaKey failed: " + t);
            return false;
        }
    }

    private void markPaused(String pkg, int g, String step, int before, int after, long settle) {
        boolean resumeNow = false;
        boolean addOwned = false;
        synchronized (L) {
            PkgState st = state(pkg);
            st.phase = "PAUSED";
            st.pauseStep = step;
            st.lastActionAt = System.currentTimeMillis();
            if (!running) {
                resumeNow = true;
            } else if (g != gen && !pkg.equals(fgPkg)) {
                // 旧一轮休息的 pause 在 stop 之后才完成：不能把它永久留在暂停态。
                resumeNow = true;
            } else {
                owned.add(pkg);
                addOwned = true;
            }
        }
        Dbg.i(TAG, "[" + shortPkg(pkg) + "] PAUSE step=" + step + " before=" + before
                + " after=" + after + " settle=" + settle + "ms OK");
        if (resumeNow && !addOwned) oneShotResume(pkg, step);
    }

    /** 479：pause 已确认但本轮先结束（提前关浮层/停服务）时，补一次有界恢复。 */
    private void oneShotResume(final String pkg, final String step) {
        final Context c = ctx;
        if (c == null) return;
        List<String> one = new ArrayList<String>();
        one.add(pkg);
        Map<String, String> steps = new LinkedHashMap<String, String>();
        steps.put(pkg, step);
        final List<String> ft = one;
        final Map<String, String> fs = steps;
        io.execute(new Runnable() {
            @Override
            public void run() {
                resumeTask(c, ft, fs, null, null);
            }
        });
    }

    private void markFailed(String pkg, int g, int before, Set<String> after) {
        markFailed(pkg, g, "", before, after);
    }

    private void markFailed(String pkg, int g, String step, int before, Set<String> after) {
        synchronized (L) {
            PkgState st = state(pkg);
            st.phase = "PAUSE_FAILED";
            if (step != null && step.length() > 0) st.pauseStep = step + "!";
            st.lastActionAt = System.currentTimeMillis();
            owned.remove(pkg);
        }
        Dbg.w(TAG, "[" + shortPkg(pkg) + "] PAUSE FAILED before=" + before
                + " after=" + (after == null ? "?" : String.valueOf(after.size()))
                + (step == null || step.length() == 0 ? "" : " step=" + step)
                + "（不再重试，结束时不会误恢复）");
    }

    /**
     * 只有「实际静音、但仍残留 active/started 轨」才算 PARTIAL。
     * 仍 audible 的失败走 PAUSE_FAILED，不进入 owned，也绝不走 R0。
     */
    private void markStopResult(String pkg, int g, String step, int baseline, ProbeWait w) {
        PlaybackProbe.Info info = w == null ? null : w.info;
        // 只看 active 轨：started 可能只是已暂停/已释放的残轨。抖音 P3
        // 常见 started=2、active=0，声音已经停了；旧判据把这种误标成 partial。
        boolean silentResidual = info != null
                && info.state == PlaybackProbe.State.SILENT
                && info.active > 0;
        if (silentResidual) {
            markPartial(pkg, g, step, baseline, info.active);
        } else {
            markPaused(pkg, g, step, baseline, info == null ? -1 : info.active,
                    w == null ? 0L : w.ms);
        }
    }

    /** 仅用于 audible=0 的静音残轨；保留 owned 供恢复尝试，但绝不重发按键。 */
    private void markPartial(String pkg, int g, String step, int before, int active) {
        boolean addOwned = false;
        boolean resumeNow = false;
        synchronized (L) {
            PkgState st = state(pkg);
            st.phase = "PAUSED_PARTIAL";
            st.pauseStep = step + "?";
            st.lastActionAt = System.currentTimeMillis();
            if (!running) {
                resumeNow = true;
            } else if (g != gen && !pkg.equals(fgPkg)) {
                // 旧一轮的 pause 在 stop 之后才确认：与 markPaused 对称，补一次恢复。
                resumeNow = true;
            } else {
                owned.add(pkg);
                addOwned = true;
            }
        }
        Dbg.w(TAG, "[" + shortPkg(pkg) + "] PAUSE step=" + step + " before=" + before
                + " active=" + active + " result=PARTIAL"
                + (addOwned ? " owned" : (resumeNow ? " resume-now" : " not-owned")));
        if (resumeNow) oneShotResume(pkg, step + "?");
    }

    private void watchTask(int g) {
        final Context c = ctx;
        if (c == null) return;
        synchronized (L) {
            if (!running || g != gen) return;
        }
        ShellAudio.Snapshot snap = ShellAudio.snapshot(c);
        if (snap == null || !snap.ok) {
            Dbg.w(TAG, "watch: 读不到 dumpsys audio（"
                    + (snap == null ? "null" : snap.detail) + "），跳过本轮");
            return;
        }
        Map<String, PlaybackProbe.Info> probes = PlaybackProbe.snapshot(c, snap);
        List<String> repress = new ArrayList<String>();
        synchronized (L) {
            for (String pkg : new ArrayList<String>(owned)) {
                PkgState st = states.get(pkg);
                if (st == null) continue;
                if ("PAUSE_FAILED".equals(st.phase) || "RESUME_FAILED".equals(st.phase)) continue;
                // 按键目标已经 partial 时绝不重发媒体键；controller partial 仍允许一次重压。
                if ("PAUSED_PARTIAL".equals(st.phase) && pkg.equals(keyPkg)) continue;
                PlaybackProbe.Info pi = probes.get(pkg);
                if (pi == null || !pi.isPlaying()) continue;
                long now = System.currentTimeMillis();
                if (now - st.lastActionAt < REPRESS_COOLDOWN_MS) {
                    Dbg.i(TAG, "watch: " + shortPkg(pkg) + " 又开始播放，冷却中（"
                            + (now - st.lastActionAt) + "ms）");
                    continue;
                }
                if (st.repress >= MAX_REPRESS) {
                    st.phase = "PAUSE_FAILED";
                    Dbg.w(TAG, "watch: " + shortPkg(pkg) + " 重压次数用尽，转 PAUSE_FAILED");
                    continue;
                }
                st.repress++;
                repress.add(pkg);
            }
        }
        for (String pkg : repress) {
            if (!alive(g)) return;
            Dbg.i(TAG, "watch: " + shortPkg(pkg) + " 重新出声 -> 重压 #"
                    + stateOf(pkg).repress);
            runPauseLadder(c, g, pkg, true, pkg.equals(keyPkg));
        }
    }

    private void end() {
        final List<String> targets;
        final Map<String, String> steps;
        final Map<String, List<MediaController>> ctrls;
        final String kp;
        final String ckp;
        final boolean ckpPaused;
        final String pauseSummary;
        final boolean wasCompat;
        synchronized (L) {
            if (!running) return;
            running = false;
            gen++;
            wasCompat = compat;
            compat = false;
            targets = new ArrayList<String>(owned);
            steps = new LinkedHashMap<String, String>();
            ctrls = new LinkedHashMap<String, List<MediaController>>();
            for (String pkg : targets) {
                PkgState st = states.get(pkg);
                steps.put(pkg, st == null ? "?" : st.pauseStep);
                if (st != null) ctrls.put(pkg, new ArrayList<MediaController>(st.ctrls));
            }
            kp = keyPkg;
            ckp = compatKeyPkg;
            ckpPaused = compatKeyPaused;
            keyPkg = "";
            compatKeyPkg = "";
            compatKeyPaused = false;
            compatKeyAttempted = false;
            pauseSummary = summaryLocked();
            owned.clear();
            states.clear();
        }
        h.removeCallbacks(watch);
        watchQueued.set(false);
        Dbg.i(TAG, "stop; " + pauseSummary);
        final Context c = ctx;
        if (c == null || targets.isEmpty()) return;
        if (wasCompat) {
            io.execute(new Runnable() {
                @Override
                public void run() {
                    resumeCompatTask(c, targets, ctrls, ckp, ckpPaused);
                }
            });
            return;
        }
        io.execute(new Runnable() {
            @Override
            public void run() {
                resumeTask(c, targets, steps, ctrls, kp);
            }
        });
    }

    /**
     * PARTIAL 的恢复：恢复本轮自己暂停的目标。先恢复“媒体键暂停已确认”的 key 目标，
     * 再恢复保存下来的 controller；key-PLAY 仍受前台/音频门禁保护，不做无差别兜底。
     */
    private void resumeCompatTask(Context c, List<String> targets,
            Map<String, List<MediaController>> storedCtrls, String compatKp,
            boolean compatKpPaused) {
        sleep(300L);
        StringBuilder sum = new StringBuilder();
        boolean keyOnly = compatKpPaused && compatKp != null && !compatKp.isEmpty();
        if (keyOnly) {
            List<MediaController> kcs = storedCtrls == null ? null : storedCtrls.get(compatKp);
            keyOnly = kcs == null || kcs.isEmpty();
        }
        // 先恢复“媒体键暂停已确认”的目标，再恢复 controller。
        // 否则先恢复的 controller 会让 isMusicActive 变 true，key-PLAY 被门禁挡掉。
        if (keyOnly) {
            if (resumeCompatKey(c, compatKp)) {
                append(sum, compatKp, null, "K2");
            } else {
                append(sum, compatKp, null, "FAILED");
            }
        }
        for (String pkg : targets) {
            if (keyOnly && pkg.equals(compatKp)) continue;
            List<MediaController> cs = storedCtrls == null ? null : storedCtrls.get(pkg);
            if (cs == null || cs.isEmpty()) {
                Dbg.w(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME FAILED（没有保存的 controller）");
                append(sum, pkg, null, "FAILED");
                continue;
            }
            int resumed = 0;
            int skipped = 0;
            int lost = 0;
            for (MediaController mc : cs) {
                int st = stateOfCtrl(mc);
                if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                    skipped++;
                    continue;
                }
                if (st == PlaybackState.STATE_NONE || st == PlaybackState.STATE_STOPPED
                        || st == PlaybackState.STATE_ERROR) {
                    lost++;
                    continue;
                }
                if (play(mc)) resumed++;
                else lost++;
            }
            if (resumed > 0) {
                sleep(350L);
                boolean heard = false;
                for (MediaController mc : cs) {
                    int st = stateOfCtrl(mc);
                    if (st == PlaybackState.STATE_PLAYING
                            || st == PlaybackState.STATE_BUFFERING) {
                        heard = true;
                        break;
                    }
                }
                if (heard) {
                    Dbg.i(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME step=C2 OK");
                    append(sum, pkg, null, "C2");
                } else {
                    Dbg.w(TAG, "PARTIAL [" + shortPkg(pkg)
                            + "] RESUME FAILED（controller 播放状态未恢复，不发全局媒体键）");
                    append(sum, pkg, null, "FAILED");
                }
            } else {
                Dbg.w(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME FAILED（skipped="
                        + skipped + " lost=" + lost + "，不发全局媒体键）");
                append(sum, pkg, null, skipped > 0 ? "R0" : "FAILED");
            }
        }
        Dbg.i(TAG, "media summary (compat): " + sum);
    }

    /**
     * 只恢复“媒体键暂停已确认”的前台应用：目标仍在前台、无其他 controller 在播、
     * 当前 isMusicActive=false，才发一次 PLAY。失败就保持暂停并记日志，绝不反复按。
     */
    private boolean resumeCompatKey(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty() || !pkg.equals(fgPkg)) {
            Dbg.i(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME key skip（已离开前台）");
            return false;
        }
        Foreground.Snap now = Foreground.snap();
        if (now == null || !pkg.equals(now.pkg) || !now.eligible
                || (now.src != Foreground.Src.A11Y_TOP
                    && now.src != Foreground.Src.A11Y_EVENT)
                || now.multi || now.floating || now.pip || now.obscured) {
            Dbg.i(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME key skip（前台不再可信）");
            return false;
        }
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        if (am.getMode() != AudioManager.MODE_NORMAL) {
            Dbg.i(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME key skip（audio mode）");
            return false;
        }
        if (am.isMusicActive()) {
            Dbg.i(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME key skip（已经有音频在播）");
            return false;
        }
        for (MediaController mc : sessions(c)) {
            String p = pkgOf(mc);
            if (p == null || p.equals(pkg)) continue;
            int st = stateOfCtrl(mc);
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                Dbg.i(TAG, "PARTIAL [" + shortPkg(pkg)
                        + "] RESUME key skip（别的 controller 在播）");
                return false;
            }
        }
        if (!sendMediaKey(c, KeyEvent.KEYCODE_MEDIA_PLAY)) return false;
        sleep(700L);
        boolean music = am.isMusicActive();
        boolean targetPlaying = false;
        for (MediaController mc : sessions(c)) {
            if (!pkg.equals(pkgOf(mc))) continue;
            int st = stateOfCtrl(mc);
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                targetPlaying = true;
                break;
            }
        }
        if (music || targetPlaying) {
            Dbg.i(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME step=K2 OK music=" + music);
            return true;
        }
        Dbg.w(TAG, "PARTIAL [" + shortPkg(pkg) + "] RESUME key no effect，保持暂停");
        return false;
    }

    /**
     * PARTIAL 的暂停：只处理拿得到、且正在播放的 controller。
     * 每个目标最多点两次 pause；controller 没进入暂停就记失败，绝不 fallback 全局媒体键。
     */
    private void compatPauseTask(int g) {
        final Context c = ctx;
        if (c == null || !alive(g)) return;
        List<MediaController> list = sessions(c);
        if (list.isEmpty()) {
            Dbg.w(TAG, "PARTIAL: 没有可枚举的媒体会话（通知监听未连接或当前无播放）");
        }
        int paused = 0;
        int failed = 0;
        int skipped = 0;
        for (MediaController mc : list) {
            if (!alive(g)) return;
            if (mc == null) continue;
            String pkg;
            try {
                pkg = mc.getPackageName();
            } catch (Throwable t) {
                continue;
            }
            if (pkg == null || pkg.isEmpty()) continue;
            if (pkg.equals(c.getPackageName())) continue;
            if (systemPkg(pkg)) continue;
            int st = stateOfCtrl(mc);
            if (st != PlaybackState.STATE_PLAYING && st != PlaybackState.STATE_BUFFERING) {
                skipped++;
                continue;
            }
            boolean ok = false;
            for (int attempt = 0; attempt < 2 && alive(g); attempt++) {
                if (!pause(mc)) break;
                sleep(attempt == 0 ? 250L : 350L);
                int now = stateOfCtrl(mc);
                if (now == PlaybackState.STATE_PLAYING
                        || now == PlaybackState.STATE_BUFFERING) {
                    continue;
                }
                ok = true;
                break;
            }
            if (ok) {
                boolean recorded = false;
                synchronized (L) {
                    if (running && g == gen) {
                        PkgState ps = state(pkg);
                        ps.phase = "PAUSED_COMPAT";
                        ps.pauseStep = "C1";
                        ps.lastActionAt = System.currentTimeMillis();
                        ps.ctrls.add(mc);
                        owned.add(pkg);
                        recorded = true;
                    }
                }
                if (!recorded) {
                    // 暂停已经点下去，但这一轮刚好结束、没被记进 owned：就地回滚，
                    // 避免媒体停在一个没人恢复的状态。
                    if (play(mc)) {
                        Dbg.w(TAG, "PARTIAL [" + shortPkg(pkg)
                                + "] 本轮已结束，已回滚 pause");
                    }
                    return;
                }
                paused++;
                Dbg.i(TAG, "PARTIAL [" + shortPkg(pkg) + "] pause OK step=C1");
            } else {
                failed++;
                Dbg.w(TAG, "PARTIAL [" + shortPkg(pkg)
                        + "] pause FAILED（controller 未进入暂停/已消失，不 fallback 媒体键）");
            }
        }
        Dbg.i(TAG, "PARTIAL pause done: paused=" + paused + " failed=" + failed
                + " skipped=" + skipped);
        if (alive(g)) compatFallback(c, g);
    }

    /**
     * PARTIAL 的受控兜底：先试前台应用自己的通知 MediaSession token；仍无 controller
     * 时才考虑一次前台媒体键。所有条件都以“不会误按别的应用”为优先。
     */
    private void compatFallback(Context c, int g) {
        final String fg;
        synchronized (L) {
            if (!running || g != gen) return;
            if (!compatFgSafe) {
                Dbg.i(TAG, "PARTIAL fallback skip（前台不是可信的无障碍快照）");
                return;
            }
            fg = fgPkg;
            if (owned.contains(fg)) {
                Dbg.i(TAG, "PARTIAL fallback skip（controller 已暂停 " + shortPkg(fg) + "）");
                return;
            }
        }
        if (fg == null || fg.isEmpty()) return;
        if (compatTryToken(c, g, fg)) return;
        compatTryMediaKey(c, g, fg);
    }

    private boolean compatTryToken(Context c, int g, String fg) {
        MediaSession.Token token = NotifListener.tokenFor(fg);
        if (token == null) {
            Dbg.i(TAG, "PARTIAL token skip（" + shortPkg(fg) + " 没有通知 MediaSession token）");
            return false;
        }
        MediaController mc = null;
        try {
            mc = new MediaController(c, token);
            if (!fg.equals(mc.getPackageName())) {
                Dbg.i(TAG, "PARTIAL token skip（包名不匹配）");
                return false;
            }
            int st = stateOfCtrl(mc);
            if (st != PlaybackState.STATE_PLAYING
                    && st != PlaybackState.STATE_BUFFERING) {
                Dbg.i(TAG, "PARTIAL token skip（state=" + st + "）");
                return false;
            }
            if (!pause(mc)) {
                Dbg.w(TAG, "PARTIAL token pause failed");
                return false;
            }
            sleep(500L);
            int now = stateOfCtrl(mc);
            if (now == PlaybackState.STATE_PLAYING
                    || now == PlaybackState.STATE_BUFFERING) {
                Dbg.w(TAG, "PARTIAL token pause no effect state=" + now);
                return false;
            }
            boolean recorded = false;
            synchronized (L) {
                if (running && g == gen && !owned.contains(fg)) {
                    PkgState ps = state(fg);
                    ps.phase = "PAUSED_COMPAT_TOKEN";
                    ps.pauseStep = "C1T";
                    ps.lastActionAt = System.currentTimeMillis();
                    ps.ctrls.add(mc);
                    owned.add(fg);
                    recorded = true;
                }
            }
            if (!recorded) {
                play(mc);
                return false;
            }
            Dbg.i(TAG, "PARTIAL [" + shortPkg(fg) + "] pause OK step=C1T（通知 token）");
            return true;
        } catch (Throwable t) {
            Dbg.w(TAG, "PARTIAL token fallback failed: " + t);
            return false;
        }
    }

    /**
     * 最后一道：前台包名 + 单音源 + 无其他播放 controller + 非通话，发一次 PAUSE。
     * 发完必须由 isMusicActive 变 false，或“原本没有该包 controller、之后出现 paused
     * controller”确认；否则不记 owned，也绝不盲发恢复。
     */
    private void compatTryMediaKey(Context c, int g, String fg) {
        synchronized (L) {
            if (!running || g != gen || !compatFgSafe || compatKeyAttempted
                    || owned.contains(fg)) return;
            compatKeyAttempted = true;
        }
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        if (!am.isMusicActive()) {
            Dbg.i(TAG, "PARTIAL key skip（isMusicActive=false）");
            return;
        }
        if (am.getMode() != AudioManager.MODE_NORMAL) {
            Dbg.i(TAG, "PARTIAL key skip（audio mode=" + am.getMode() + "）");
            return;
        }
        List<MediaController> before = sessions(c);
        boolean targetPlaying = false;
        boolean otherPlaying = false;
        boolean hadTargetCtrl = false;
        for (MediaController mc : before) {
            String pkg = pkgOf(mc);
            if (pkg == null) continue;
            if (pkg.equals(fg)) {
                hadTargetCtrl = true;
                int st = stateOfCtrl(mc);
                if (st == PlaybackState.STATE_PLAYING
                        || st == PlaybackState.STATE_BUFFERING) targetPlaying = true;
            } else if (!systemPkg(pkg)) {
                int st = stateOfCtrl(mc);
                if (st == PlaybackState.STATE_PLAYING
                        || st == PlaybackState.STATE_BUFFERING) otherPlaying = true;
            }
        }
        if (targetPlaying) {
            Dbg.i(TAG, "PARTIAL key skip（目标 controller 仍在播放）");
            return;
        }
        if (otherPlaying) {
            Dbg.i(TAG, "PARTIAL key skip（还有别的播放 controller）");
            return;
        }
        if (!sendMediaKey(c, KeyEvent.KEYCODE_MEDIA_PAUSE)) {
            Dbg.w(TAG, "PARTIAL key send failed");
            return;
        }
        Dbg.i(TAG, "PARTIAL key sent PAUSE fg=" + shortPkg(fg)
                + " hadCtrl=" + hadTargetCtrl);
        sleep(900L);
        boolean music = am.isMusicActive();
        List<MediaController> after = sessions(c);
        List<MediaController> targetPaused = new ArrayList<MediaController>();
        boolean otherAfter = false;
        for (MediaController mc : after) {
            String pkg = pkgOf(mc);
            if (pkg == null) continue;
            int st = stateOfCtrl(mc);
            boolean playing = st == PlaybackState.STATE_PLAYING
                    || st == PlaybackState.STATE_BUFFERING;
            if (pkg.equals(fg)) {
                if (st == PlaybackState.STATE_PAUSED) targetPaused.add(mc);
            } else if (!systemPkg(pkg) && playing) {
                otherAfter = true;
            }
        }
        if (otherAfter) {
            Dbg.w(TAG, "PARTIAL key unconfirmed（另一个 controller 开始播放）");
            return;
        }
        boolean confirmed = !music || (!hadTargetCtrl && !targetPaused.isEmpty());
        if (!confirmed) {
            Dbg.w(TAG, "PARTIAL key unconfirmed（music=" + music
                    + " targetPaused=" + targetPaused.size() + "），不记 owned");
            return;
        }
        synchronized (L) {
            if (!running || g != gen || owned.contains(fg)) return;
            PkgState ps = state(fg);
            ps.phase = "PAUSED_COMPAT_KEY";
            ps.pauseStep = "K1";
            ps.lastActionAt = System.currentTimeMillis();
            ps.ctrls.addAll(targetPaused);
            owned.add(fg);
            compatKeyPkg = fg;
            compatKeyPaused = true;
        }
        Dbg.i(TAG, "PARTIAL [" + shortPkg(fg) + "] pause OK step=K1（前台媒体键）music="
                + music);
    }

    private static String pkgOf(MediaController mc) {
        if (mc == null) return null;
        try {
            return mc.getPackageName();
        } catch (Throwable t) {
            return null;
        }
    }

    private static int stateOfCtrl(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            return ps == null ? PlaybackState.STATE_NONE : ps.getState();
        } catch (Throwable t) {
            return PlaybackState.STATE_NONE;
        }
    }

    /**
     * 恢复：先一次性把所有 play 命令发出去（不再按包各自阻塞等待），再由一个
     * 单一观测者在有界窗口内确认。系统音频焦点会给 play 叠加 2 秒淡出/淡入，
     * 瞬时音量不能当作“恢复成功”的判据；这里改用会话 PLAYING 或轨道 active。
     */
    private void resumeTask(Context c, List<String> targets, Map<String, String> pauseSteps,
                           Map<String, List<MediaController>> storedCtrls, String kp) {
        sleep(400L);
        StringBuilder sum = new StringBuilder();
        final String kpFirst = (kp != null && !kp.isEmpty() && targets.contains(kp)) ? kp : "";
        List<String> ordered = new ArrayList<String>();
        if (!kpFirst.isEmpty()) ordered.add(kpFirst);
        for (String pkg : targets) {
            if (!pkg.equals(kpFirst)) ordered.add(pkg);
        }
        final int myGen;
        synchronized (L) { myGen = gen; }

        ShellAudio.Snapshot before = ShellAudio.snapshot(c);
        PlaybackProbe.Flinger beforeFl = PlaybackProbe.flingerRead();
        List<String> pending = new ArrayList<String>();
        Map<String, List<MediaController>> ctrlsOf = new LinkedHashMap<String, List<MediaController>>();
        Map<String, String> result = new LinkedHashMap<String, String>();

        // 先恢复 keyTarget：如果它在暂停时靠媒体键停住，等 controller 先恢复会抢走
        // mediaButton，导致 keyTarget 的 R3 永远 skip。keyTarget 先起来，其他 controller 再起。
        if (!kpFirst.isEmpty()) {
            String pauseState = pauseSteps == null ? null : pauseSteps.get(kpFirst);
            if ("PAUSE_FAILED".equals(pauseState)) {
                Dbg.i(TAG, "[" + shortPkg(kpFirst) + "] RESUME skip (pause failed)");
                result.put(kpFirst, "skip");
            } else {
                ShellAudio.MediaButton mb0 = ShellAudio.mediaButton(c);
                Dbg.i(TAG, "RESUME pre mb="
                        + (mb0.ok && mb0.pkg != null ? shortPkg(mb0.pkg) : "?")
                        + " kp=" + shortPkg(kpFirst));
                List<MediaController> cs = storedCtrls == null
                        ? controllers(c, kpFirst) : storedCtrls.get(kpFirst);
                String step = resumeKeyTargetFirst(c, kpFirst, pauseState, cs,
                        before, beforeFl, myGen, ctrlsOf);
                result.put(kpFirst, step);
                if ("FAILED".equals(step)) notifyResumeFail(c, kpFirst);
                // 让后续 controller 的 R0 判断用新的快照，而不是 keyTarget 恢复前的旧状态。
                before = ShellAudio.snapshot(c);
                beforeFl = PlaybackProbe.flingerRead();
            }
        }

        // 阶段 1：一次共享快照做 R0 判断，然后把其余目标的 play 全部发出去。
        for (String pkg : ordered) {
            if (pkg.equals(kpFirst)) continue;
            String pauseState = pauseSteps == null ? null : pauseSteps.get(pkg);
            if ("PAUSE_FAILED".equals(pauseState)) {
                Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME skip (pause failed)");
                result.put(pkg, "skip");
                continue;
            }
            // 479：stop 竞态补恢复没有存量 controller，现取目标自己的会话；
            // 旧实现传 null 会直接 R2 skip → deadline 后误报 RESUME FAILED。
            List<MediaController> cs = storedCtrls == null
                    ? controllers(c, pkg) : storedCtrls.get(pkg);
            ctrlsOf.put(pkg, cs);
            PlaybackProbe.Info bi = PlaybackProbe.probeWithFlinger(pkg, before, beforeFl);
            boolean partial = pauseState != null && pauseState.endsWith("?");
            if (bi != null && bi.isPlaying() && !partial) {
                Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME step=R0 already playing active=" + bi.active);
                result.put(pkg, "R0");
                continue;
            }
            if (bi != null && bi.isAudible() && partial) {
                Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME PARTIAL already audible; "
                        + "try stored controller, no R0");
            }
            int played = 0;
            if (cs != null) {
                for (MediaController mc : cs) {
                    if (play(mc)) played++;
                }
            }
            if (played == 0) {
                Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME step=R2 skip (no stored controller)");
            } else {
                Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME batch play controllers=" + played);
            }
            pending.add(pkg);
        }

        // 阶段 2：单一观测者，每 250ms 共享一次 snapshot + 一次 flinger。
        long start = System.currentTimeMillis();
        while (!pending.isEmpty() && System.currentTimeMillis() - start < RESUME_DEADLINE_MS) {
            if (roundChanged(myGen)) break;
            ShellAudio.Snapshot snap = ShellAudio.snapshot(c);
            if (snap == null || !snap.ok) {
                sleep(POLL_MS);
                continue;
            }
            PlaybackProbe.Flinger fl = PlaybackProbe.flingerRead();
            long t = System.currentTimeMillis() - start;
            for (int i = pending.size() - 1; i >= 0; i--) {
                String pkg = pending.get(i);
                PlaybackProbe.Info info = PlaybackProbe.probeWithFlinger(pkg, snap, fl);
                if (resumeSignal(info, ctrlsOf.get(pkg))) {
                    Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME step=R2 OK t=" + t + "ms active="
                            + (info == null ? -1 : info.active) + " state="
                            + (info == null ? "?" : info.state));
                    result.put(pkg, "R2");
                    pending.remove(i);
                }
            }
            sleep(POLL_MS);
        }

        for (String pkg : pending) {
            Dbg.w(TAG, "[" + shortPkg(pkg) + "] RESUME FAILED（deadline "
                    + RESUME_DEADLINE_MS + "ms）");
            notifyResumeFail(c, pkg);
            result.put(pkg, "FAILED");
        }
        for (String pkg : ordered) {
            String step = result.get(pkg);
            append(sum, pkg, pauseSteps, step == null ? "FAILED" : step);
        }
        Dbg.i(TAG, "media summary: " + sum);
    }

    /**
     * FULL 的 keyTarget 先恢复：先试 controller，再在 mediaButton 仍归它时发一次 PLAY。
     * 这样不会等其他 controller 恢复后抢走媒体键，导致目标只剩 R3 skip。
     */
    private String resumeKeyTargetFirst(Context c, String pkg, String pauseState,
            List<MediaController> cs, ShellAudio.Snapshot before,
            PlaybackProbe.Flinger beforeFl, int myGen,
            Map<String, List<MediaController>> ctrlsOf) {
        ctrlsOf.put(pkg, cs);
        PlaybackProbe.Info bi = PlaybackProbe.probeWithFlinger(pkg, before, beforeFl);
        boolean partial = pauseState != null && pauseState.endsWith("?");
        if (bi != null && bi.isPlaying() && !partial) {
            Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME step=R0 already playing active=" + bi.active);
            return "R0";
        }
        if (bi != null && bi.isAudible() && partial) {
            Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME PARTIAL already audible; "
                    + "try stored controller, no R0");
        }
        int played = 0;
        if (cs != null) {
            for (MediaController mc : cs) {
                if (play(mc)) played++;
            }
        }
        if (played > 0) {
            Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME key-first play controllers=" + played);
        }
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < RESUME_KEY_MS) {
            if (roundChanged(myGen)) break;
            ShellAudio.Snapshot snap = ShellAudio.snapshot(c);
            if (snap == null || !snap.ok) {
                sleep(POLL_MS);
                continue;
            }
            PlaybackProbe.Info info = PlaybackProbe.probeWithFlinger(pkg, snap,
                    PlaybackProbe.flingerRead());
            if (resumeSignal(info, cs)) {
                Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME step=R2 OK t="
                        + (System.currentTimeMillis() - start) + "ms active="
                        + (info == null ? -1 : info.active) + " state="
                        + (info == null ? "?" : info.state));
                return "R2";
            }
            sleep(POLL_MS);
        }

        ShellAudio.MediaButton mbi = ShellAudio.mediaButton(c);
        String mb = mbi.ok ? mbi.pkg : null;
        if (!mbi.ok) {
            Dbg.w(TAG, "[" + shortPkg(pkg) + "] RESUME step=R3 skip (media_session unreadable)");
            return "FAILED";
        }
        if (!pkg.equals(mb)) {
            Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME step=R3 skip (mediaButton="
                    + (mb == null ? "?" : shortPkg(mb)) + ")");
            return "FAILED";
        }
        if (!sendMediaKey(c, KeyEvent.KEYCODE_MEDIA_PLAY)) return "FAILED";
        long rs = System.currentTimeMillis();
        while (System.currentTimeMillis() - rs < RESUME_KEY_MS) {
            if (roundChanged(myGen)) break;
            ShellAudio.Snapshot snap = ShellAudio.snapshot(c);
            if (snap == null || !snap.ok) {
                sleep(POLL_MS);
                continue;
            }
            PlaybackProbe.Info info = PlaybackProbe.probeWithFlinger(pkg, snap,
                    PlaybackProbe.flingerRead());
            if (resumeSignal(info, cs)) {
                Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME step=R3 OK t="
                        + (System.currentTimeMillis() - rs) + "ms active="
                        + (info == null ? -1 : info.active) + " state="
                        + (info == null ? "?" : info.state));
                return "R3";
            }
            sleep(POLL_MS);
        }
        Dbg.i(TAG, "[" + shortPkg(pkg) + "] RESUME step=R3 key PLAY no confirm");
        return "FAILED";
    }

    /** 恢复成功的信号：会话已 PLAYING/BUFFERING，或至少一条轨道在走（active>0）。 */
    private static boolean resumeSignal(PlaybackProbe.Info info, List<MediaController> cs) {
        if (cs != null) {
            for (MediaController mc : cs) {
                int st = stateOfCtrl(mc);
                if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                    return true;
                }
            }
        }
        return info != null && info.started > 0 && info.active > 0;
    }

    private boolean roundChanged(int myGen) {
        synchronized (L) {
            return gen != myGen;
        }
    }

    private void append(StringBuilder sb, String pkg, Map<String, String> pauseSteps, String resume) {
        if (sb.length() > 0) sb.append(", ");
        String ps = pauseSteps == null ? "?" : pauseSteps.get(pkg);
        sb.append(shortPkg(pkg)).append(" pause=").append(ps == null ? "?" : ps)
                .append(" resume=").append(resume);
    }

    private String summaryLocked() {
        StringBuilder sb = new StringBuilder("media pause:");
        if (states.isEmpty()) return sb.append(" none").toString();
        for (PkgState st : states.values()) {
            sb.append(' ').append(shortPkg(st.pkg)).append('=').append(st.phase)
                    .append('/').append(st.pauseStep);
        }
        return sb.toString();
    }

    private PkgState state(String pkg) {
        PkgState st = states.get(pkg);
        if (st == null) {
            st = new PkgState(pkg);
            states.put(pkg, st);
        }
        return st;
    }

    private PkgState stateOf(String pkg) {
        synchronized (L) {
            return state(pkg);
        }
    }

    private boolean alive(int g) {
        synchronized (L) {
            return running && g == gen;
        }
    }

    /**
     * 配额：首轮 1 发 + 巡检最多 2 发；同一包的两次切换键之间至少隔 3s。
     * 这样既不会「发完立刻补发」把已暂停的又切回播放，也保留有限的守护重压。
     */
    private boolean markToggleSend(String pkg) {
        synchronized (L) {
            PkgState st = state(pkg);
            long now = System.currentTimeMillis();
            if (st.toggleSends >= MAX_TOGGLES) return false;
            if (st.toggleSends > 0 && now - st.lastToggleAt < REPRESS_COOLDOWN_MS) return false;
            st.toggleSends++;
            st.lastToggleAt = now;
            st.lastActionAt = now;
            return true;
        }
    }

    private Map<String, String> pkgStates(Context c, String pkg) {
        Map<String, Map<String, String>> all = ShellAudio.trackStates(c);
        if (all == null) return null;
        Map<String, String> m = all.get(pkg);
        return m == null ? Collections.<String, String>emptyMap() : m;
    }

    /** 读一次当前 started 轨道集合；读不到返回 null（markFailed 日志用）。 */
    private static Set<String> startedNow(Context c, String pkg) {
        ShellAudio.Snapshot s = ShellAudio.snapshot(c);
        if (s == null || !s.ok) return null;
        return startedOf(s.statesOf(pkg));
    }

    private static Set<String> startedOf(Map<String, String> m) {
        Set<String> out = new LinkedHashSet<String>();
        if (m == null) return out;
        for (Map.Entry<String, String> e : m.entrySet()) {
            if ("started".equals(e.getValue())) out.add(e.getKey());
        }
        return out;
    }

    /** paused 轨道数量；用于区分“播放中预加载 1 条 paused”和“用户暂停后多条 paused”。 */
    private static int pausedCount(Map<String, String> m) {
        if (m == null) return 0;
        int n = 0;
        for (String s : m.values()) {
            if ("paused".equals(s)) n++;
        }
        return n;
    }

    /** 有 paused 轨道就说明目标已被暂停（抖音暂停后常驻轨仍 started）。 */
    private static boolean hasPaused(Map<String, String> m) {
        if (m == null) return false;
        for (String s : m.values()) {
            if ("paused".equals(s)) return true;
        }
        return false;
    }

    /** 有 started 且不是“只剩一条常驻轨 + paused”的用户暂停态。 */
    private static boolean looksPlaying(Map<String, String> m) {
        Set<String> started = startedOf(m);
        if (started.isEmpty()) return false;
        return pausedCount(m) < 2 || started.size() > 1;
    }

    /**
     * 判断是否已停：轨道清空，或 baseline 里的轨道只少不多（严格子集）。
     * 抖音一条视频常有 2 条 AudioTrack，暂停后只停视频轨、常驻轨仍 started，
     * 因此不能要求 started 集合为空。
     */
    private static boolean stoppedSnap(Map<String, String> m, Set<String> baseline) {
        if (m == null) return false;
        Set<String> started = startedOf(m);
        if (started.isEmpty()) return true;
        if (baseline == null || baseline.isEmpty()) return false;
        return started.size() < baseline.size() && baseline.containsAll(started);
    }

    /**
     * 用 audio_flinger 的真实 active/volume 判断批量目标的最终状态。
     * wantAudible=false：连续两次 SILENT/STOPPED 才算停；
     * wantAudible=true：连续两次 AUDIBLE 才算恢复。
     * UNKNOWN 不匹配任何目标状态，只能等到超时或失败。
     */
    private ProbeWait waitProbe(Context c, String pkg, long timeout,
                                boolean wantAudible, int g) {
        long start = System.currentTimeMillis();
        PlaybackProbe.Info last = null;
        boolean lastMatch = false;
        int reads = 0;
        while (true) {
            // 479：pause 一旦发出，就等有界确认跑完；只有“新一轮已开始”才中止。
            // 提前 stop（running=false）时继续轮询，确认成功后由 markPaused /
            // markPartial 的 stop 分支补一次恢复，避免本轮永远停在 PAUSING。
            if (g > 0) {
                synchronized (L) {
                    if (running && g != gen) return null;
                }
            }
            ShellAudio.Snapshot s = ShellAudio.snapshot(c);
            if (s == null || !s.ok) {
                last = new PlaybackProbe.Info(PlaybackProbe.State.UNKNOWN, 0, 0, 0,
                        "read failed");
            } else {
                last = PlaybackProbe.probe(c, pkg, s);
            }
            reads++;
            boolean match = last != null && (wantAudible
                    ? last.isAudible()
                    : (last.state == PlaybackProbe.State.SILENT
                    || last.state == PlaybackProbe.State.STOPPED));
            if (match && lastMatch) {
                return new ProbeWait(last, true, System.currentTimeMillis() - start, reads);
            }
            lastMatch = match;
            long spent = System.currentTimeMillis() - start;
            if (spent >= timeout) break;
            sleep(Math.min(POLL_MS, timeout - spent));
        }
        return new ProbeWait(last, false, System.currentTimeMillis() - start, reads);
    }

    private static int activeOf(ProbeWait w) {
        return w == null || w.info == null ? -1 : w.info.active;
    }

    private static long waitMs(ProbeWait w) {
        return w == null ? 0L : w.ms;
    }

    private Settle pollStopped(Context c, String pkg, Set<String> baseline, long timeout,
                               boolean checkGen, int g) {
        long start = System.currentTimeMillis();
        Set<String> last = null;
        boolean lastMatch = false;
        int reads = 0;
        while (true) {
            if (checkGen && !alive(g)) return null;
            Map<String, String> m = pkgStates(c, pkg);
            reads++;
            if (m != null) {
                Set<String> cur = startedOf(m);
                boolean match = stoppedSnap(m, baseline);
                if (match && lastMatch) {
                    return new Settle(cur, true, System.currentTimeMillis() - start, reads);
                }
                last = cur;
                lastMatch = match;
            }
            long spent = System.currentTimeMillis() - start;
            if (spent >= timeout) break;
            sleep(Math.min(POLL_MS, timeout - spent));
        }
        if (lastMatch) {
            if (checkGen && !alive(g)) return null;
            Map<String, String> m = pkgStates(c, pkg);
            reads++;
            if (m != null && stoppedSnap(m, baseline)) {
                return new Settle(startedOf(m), true, System.currentTimeMillis() - start, reads);
            }
            last = startedOf(m);
        }
        return new Settle(last, false, System.currentTimeMillis() - start, reads);
    }

    private Settle pollPlaying(Context c, String pkg, Set<String> pausedStarted, long timeout) {
        long start = System.currentTimeMillis();
        Set<String> last = null;
        boolean lastMatch = false;
        int reads = 0;
        while (true) {
            Map<String, String> m = pkgStates(c, pkg);
            reads++;
            if (m != null) {
                Set<String> cur = startedOf(m);
                boolean grew = pausedStarted == null || pausedStarted.isEmpty()
                        || cur.size() > pausedStarted.size() || !cur.containsAll(pausedStarted);
                boolean match = !cur.isEmpty() && (pausedCount(m) < 2 || cur.size() > 1) && grew;
                if (match && lastMatch) {
                    return new Settle(cur, true, System.currentTimeMillis() - start, reads);
                }
                last = cur;
                lastMatch = match;
            }
            long spent = System.currentTimeMillis() - start;
            if (spent >= timeout) break;
            sleep(Math.min(POLL_MS, timeout - spent));
        }
        if (lastMatch) {
            Map<String, String> m = pkgStates(c, pkg);
            reads++;
            if (m != null) {
                Set<String> cur = startedOf(m);
                boolean grew = pausedStarted == null || pausedStarted.isEmpty()
                        || cur.size() > pausedStarted.size() || !cur.containsAll(pausedStarted);
                if (!cur.isEmpty() && (pausedCount(m) < 2 || cur.size() > 1) && grew) {
                    return new Settle(cur, true, System.currentTimeMillis() - start, reads);
                }
                last = cur;
            }
        }
        return new Settle(last, false, System.currentTimeMillis() - start, reads);
    }

    private void notifyResumeFail(Context c, String pkg) {
        try {
            ReminderService.ensureChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService("notification");
            if (nm == null) return;
            String label;
            try {
                label = Util.appLabel(c, pkg);
            } catch (Throwable t) {
                label = shortPkg(pkg);
            }
            Notification.Builder b = new Notification.Builder(c, ReminderService.CH)
                    .setSmallIcon(R.drawable.ic_timer)
                    .setContentTitle("休息结束")
                    .setContentText(label + " 未能自动恢复，请手动继续")
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true);
            nm.notify(0x2500 + Math.abs(pkg.hashCode() % 1000), b.build());
        } catch (Throwable t) {
            Dbg.w(TAG, "notifyResumeFail: " + t);
        }
    }

    private static int count(Settle s) {
        if (s == null) return -1;
        return s.tracks == null ? -1 : s.tracks.size();
    }

    private static long ms(Settle s) {
        return s == null ? 0L : s.ms;
    }

    private static boolean pause(MediaController mc) {
        try {
            mc.getTransportControls().pause();
            return true;
        } catch (Throwable t) {
            Dbg.w(TAG, "pause fail " + t);
            return false;
        }
    }

    private static boolean play(MediaController mc) {
        try {
            mc.getTransportControls().play();
            return true;
        } catch (Throwable t) {
            Dbg.w(TAG, "play fail " + t);
            return false;
        }
    }

    private static boolean isLive(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            if (ps == null) return false;
            int s = ps.getState();
            return s != PlaybackState.STATE_NONE
                    && s != PlaybackState.STATE_STOPPED
                    && s != PlaybackState.STATE_ERROR;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean hasPlayingController(List<MediaController> cs) {
        if (cs == null) return false;
        for (MediaController mc : cs) {
            int st = stateOfCtrl(mc);
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                return true;
            }
        }
        return false;
    }

    private static boolean allControllersPaused(List<MediaController> cs) {
        if (cs == null || cs.isEmpty()) return false;
        boolean seen = false;
        for (MediaController mc : cs) {
            int st = stateOfCtrl(mc);
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                return false;
            }
            if (st == PlaybackState.STATE_PAUSED || st == PlaybackState.STATE_STOPPED
                    || st == PlaybackState.STATE_NONE) {
                seen = true;
            }
        }
        return seen;
    }

    private static ProbeWait controllerPausedProbe() {
        return new ProbeWait(
                new PlaybackProbe.Info(PlaybackProbe.State.SILENT, 0, 0, 0, "controller paused"),
                true, 0L, 0);
    }

    /** 只把“正在播放/缓冲”的 controller 作为可暂停目标；paused/stopped 的旧会话不碰。 */
    private static List<MediaController> playingControllers(Context c, String pkg) {
        List<MediaController> out = new ArrayList<MediaController>();
        for (MediaController mc : controllers(c, pkg)) {
            try {
                PlaybackState ps = mc.getPlaybackState();
                if (ps == null) continue;
                int s = ps.getState();
                if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING) {
                    out.add(mc);
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static boolean hasLiveCtrl(List<MediaController> cs) {
        if (cs == null) return false;
        for (MediaController mc : cs) {
            if (isLive(mc)) return true;
        }
        return false;
    }

    private static List<MediaController> controllers(Context c, String pkg) {
        List<MediaController> out = new ArrayList<MediaController>();
        if (pkg == null || pkg.isEmpty()) return out;
        for (MediaController mc : sessions(c)) {
            try {
                if (mc != null && pkg.equals(mc.getPackageName())) out.add(mc);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /**
     * 系统 UI、桌面、手势浮层等不应作为暂停目标。
     *
     * 只排除「确定不是媒体内容」的通用系统组件（AOSP 名称在各 OEM 上基本稳定），
     * OEM 专属前缀仅在用户可见的 launcher/手势/系统 UI 命名空间下排除，
     * 避免像旧的 vivo/bbk 硬编码那样漏掉别的 ROM，也避免把真实媒体误伤。
     */
    static boolean systemPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (pkg.equals("android") || pkg.equals("com.android.systemui")
                || pkg.equals("com.android.settings")
                || pkg.equals("com.android.packageinstaller")
                || pkg.equals("com.google.android.packageinstaller")
                || pkg.equals("com.android.permissioncontroller")
                || pkg.startsWith("com.android.permissioncontroller.")
                || pkg.equals("com.android.launcher")
                || pkg.startsWith("com.android.launcher.")
                || pkg.equals("com.android.launcher3")
                || pkg.startsWith("com.android.launcher3.")
                || pkg.equals("com.android.systemui.plugin")
                || pkg.startsWith("com.android.systemui.")) {
            return true;
        }
        String low = pkg.toLowerCase(java.util.Locale.US);
        if (low.indexOf("launcher") >= 0 && (low.startsWith("com.android.")
                || low.startsWith("com.google.") || low.startsWith("com.sec.android.")
                || low.startsWith("com.miui.") || low.startsWith("com.huawei.")
                || low.startsWith("com.hihonor.") || low.startsWith("com.oppo.")
                || low.startsWith("com.coloros.") || low.startsWith("com.oplus.")
                || low.startsWith("com.vivo.") || low.startsWith("com.bbk.")
                || low.startsWith("com.iqoo."))) {
            return true;
        }
        // 手势/导航浮层（vivo upslde、各家 gesture/navigation 包）：只排 OEM 命名空间内的。
        if (low.indexOf("gesture") >= 0 || low.indexOf("navigation") >= 0
                || low.indexOf("upslide") >= 0 || low.indexOf("navi") >= 0) {
            return low.startsWith("com.vivo.") || low.startsWith("com.bbk.")
                    || low.startsWith("com.iqoo.") || low.startsWith("com.oppo.")
                    || low.startsWith("com.coloros.") || low.startsWith("com.oplus.")
                    || low.startsWith("com.miui.") || low.startsWith("com.huawei.")
                    || low.startsWith("com.hihonor.") || low.startsWith("com.sec.android.")
                    || low.startsWith("com.android.");
        }
        return false;
    }

    private static String shortPkg(String pkg) {
        if (pkg == null) return "?";
        int i = pkg.lastIndexOf('.');
        return i > 0 ? pkg.substring(i + 1) : pkg;
    }

    /**
     * NONE：每轮休息最多提示一次，不启动 watch、不暂停、不发任何媒体键。
     * 5 秒去重防止短时间内 stop/start 重复弹提示。
     */
    private static void hintUnavailable(Context c, String why) {
        long now = System.currentTimeMillis();
        synchronized (HINT_L) {
            if (now - lastHintAt < 5000L) return;
            lastHintAt = now;
        }
        Dbg.w(TAG, "NONE: 媒体暂停不可用（" + why + "），本轮不暂停、不发媒体键");
        try {
            final Context app = c.getApplicationContext() != null
                    ? c.getApplicationContext() : c;
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Toast.makeText(app, "媒体暂停不可用：需要 Shizuku 或通知使用权",
                                Toast.LENGTH_SHORT).show();
                    } catch (Throwable t) {
                        Dbg.w(TAG, "toast fail " + t);
                    }
                }
            });
        } catch (Throwable t) {
            Dbg.w(TAG, "hint fail " + t);
        }
    }

    private static void sleep(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static ComponentName comp(Context context) {
        return new ComponentName(context, NotifListener.class);
    }

    static List<MediaController> sessions(Context context) {
        List<MediaController> out = new ArrayList<MediaController>();
        try {
            MediaSessionManager m = (MediaSessionManager) context.getSystemService("media_session");
            if (m == null) return out;
            out.addAll(m.getActiveSessions(comp(context)));
        } catch (Throwable t) {
            Dbg.w(TAG, "sessions: " + t);
        }
        return out;
    }

    static boolean canRead(Context context) {
        try {
            MediaSessionManager m = (MediaSessionManager) context.getSystemService("media_session");
            return m != null && (m.getActiveSessions(comp(context)) != null);
        } catch (Throwable t) {
            return false;
        }
    }

    private static final class PkgState {
        final String pkg;
        int baseline;
        Set<String> baselineTracks = Collections.emptySet();
        String phase = "IDLE";
        String pauseStep = "";
        String resumeStep = "";
        int repress;
        int toggleSends;
        long lastActionAt;
        long lastToggleAt;
        final List<MediaController> ctrls = new ArrayList<MediaController>();

        PkgState(String pkg) {
            this.pkg = pkg;
        }
    }

    private static final class Settle {
        final Set<String> tracks;
        final boolean confirmed;
        final long ms;
        final int reads;

        Settle(Set<String> tracks, boolean confirmed, long ms, int reads) {
            this.tracks = tracks;
            this.confirmed = confirmed;
            this.ms = ms;
            this.reads = reads;
        }
    }

    private static final class ProbeWait {
        final PlaybackProbe.Info info;
        final boolean ok;
        final long ms;
        final int reads;

        ProbeWait(PlaybackProbe.Info info, boolean ok, long ms, int reads) {
            this.info = info;
            this.ok = ok;
            this.ms = ms;
            this.reads = reads;
        }
    }
}
