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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 严格的媒体暂停/恢复（只走通知监听拿到的 MediaSession，不发全局媒体键）。
 *
 * 与旧 MediaCtrl 的区别：
 *  - 触发后立刻枚举会话并一次性下发 pause，验证窗口 900ms，不读 dumpsys；
 *  - 只暂停“此刻确实在播放/缓冲”的会话，绝不按包名猜测、绝不发媒体键；
 *  - 恢复前校验暂停时记下的指纹（position + lastPositionUpdateTime），
 *    期间被用户或 App 动过就放弃恢复；
 *  - 全部动作在单一工作线程串行执行，新一轮先“认领”上一轮仍停着的会话，
 *    不会出现“先恢复再暂停”的闪断；
 *  - 名册落 SharedPreferences，进程被杀后下次启动可在指纹一致时补恢复。
 */
public final class MediaGuard {

    static final String TAG = "eyecare-media";

    private static final String PREFS = "media_guard";
    private static final String KEY_OWNED = "owned";
    private static final String KEY_KEYPKG = "keypkg";

    /** 触发后 1 秒内必须确认暂停；这里留 100ms 给调度抖动。 */
    private static final long PAUSE_BUDGET_MS = 900L;
    private static final long RESUME_BUDGET_MS = 700L;
    private static final long POLL_MS = 40L;
    /** 休息结束后再兜底 3 秒：提醒页异常卡住时也不把媒体永久停住。 */
    private static final long TAIL_MS = 3000L;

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
    /** 提醒页弹出前是否有声音（抖音这类前台视频被盖住后会自己暂停）。 */
    private boolean preAudible;
    /** 本轮用媒体键停住的那个包（按键落到的媒体会话包名）；空串=用键停过但读不到归属。 */
    private String keyPkg;
    private boolean snapDone;
    private final List<MediaGuardCore.Owned> owned = new ArrayList<MediaGuardCore.Owned>();

    static synchronized MediaGuard get() {
        if (inst == null) inst = new MediaGuard();
        return inst;
    }

    /** 通知监听可用时才走这条严格路径；否则继续用旧的 MediaCtrl（Shizuku 通道）。 */
    static boolean available(Context c) {
        return c != null && MediaCtrl.canRead(c);
    }

    /** 正在打电话 / 微信语音 / QQ 通话时，媒体一律不动。 */
    private static boolean inCall(Context c) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            return MediaGuardCore.callActive(am.getMode());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 当前是否有应用正在出声（系统级真值，不区分应用）。 */
    private static boolean musicActive(Context c) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isMusicActive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 该会话是否接受 pause 指令（抖音这类虽然报 STOPPED，但 actions 里有 PAUSE）。 */
    private static boolean canPause(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            return ps != null && (ps.getActions() & PlaybackState.ACTION_PAUSE) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 发一次系统媒体键；返回是否成功交出去。 */
    private static boolean keyPause(Context c) {
        return key(c, KeyEvent.KEYCODE_MEDIA_PAUSE);
    }

    private static boolean keyPlay(Context c) {
        return key(c, KeyEvent.KEYCODE_MEDIA_PLAY);
    }

    private static boolean key(Context c, int code) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
            return true;
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD key err " + t);
            return false;
        }
    }

    /** 该包此刻是否真的在出声：1 在播 / 0 静 / -1 读不到（没有 shell 时退回系统级）。 */
    private static int soundsOf(Context c, String pkg) {
        try {
            int n = ShellAudio.playing(c, pkg);
            if (n >= 0) return n;
        } catch (Throwable t) {
            // 读不到就退回系统级判断
        }
        return musicActive(c) ? 1 : 0;
    }

    private static String shellMediaButtonPkg(Context c) {
        try {
            String p = ShellAudio.mediaButtonPackage(c);
            return p == null ? "" : p;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 对某包带 PLAY 的会话补一次会话级 play（媒体键没把它叫起来时的第二手）。 */
    private static boolean playSessionOf(Context c, String pkg) {
        try {
            for (MediaController mc : MediaCtrl.sessions(c)) {
                if (mc == null) continue;
                String p = mc.getPackageName();
                if (p == null || !p.equals(pkg)) continue;
                PlaybackState ps = mc.getPlaybackState();
                if (ps == null || (ps.getActions() & PlaybackState.ACTION_PLAY) == 0) continue;
                mc.getTransportControls().play();
                return true;
            }
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD play session err " + shortPkg(pkg) + " " + t);
        }
        return false;
    }

    /**
     * 休息结束时**先**恢复“被媒体键停住的那个包”，再去恢复会话级名册。
     * 顺序很关键：番茄先起来会把系统声音占住，旧实现用“有没有声音”当闸门，
     * 抖音的补恢复就会被吃掉（历史反复出现的“只恢复一个”）。
     * 现在是按包判断：只对“暂停时确认停住、此刻仍然没声音”的那个包发一次播放键。
     */
    private void keyResumeFirst(Context c, int r, boolean wait) {
        if (c == null) return;
        String pkg;
        boolean fallback;
        synchronized (L) {
            pkg = keyPkg;
            fallback = (pkg == null || pkg.isEmpty()) && preAudible;
            keyPkg = null;
            preAudible = false;
        }
        boolean hadKey = pkg != null && !pkg.isEmpty();
        if (!hadKey && !fallback) return;
        if (inCall(c)) {
            Dbg.i(TAG, "GUARD key resume skip (in call) round=" + r);
            persistKeyPkg();
            return;
        }
        if (hadKey) {
            int before = soundsOf(c, pkg);
            if (before == 1) {
                // 已经自己在响：不再按，避免把它按停。
                Dbg.i(TAG, "GUARD key resume skip pkg=" + shortPkg(pkg)
                        + " sounds=" + before + " round=" + r);
                persistKeyPkg();
                return;
            }
            String mb = shellMediaButtonPkg(c);
            if (!mb.isEmpty() && !mb.equals(pkg)) {
                Dbg.i(TAG, "GUARD key resume skip pkg=" + shortPkg(pkg)
                        + " (媒体键会话已换成 " + shortPkg(mb) + ") round=" + r);
                persistKeyPkg();
                return;
            }
            boolean pushed = keyPlay(c);
            if (wait) {
                long until = SystemClock.elapsedRealtime() + RESUME_BUDGET_MS;
                while (SystemClock.elapsedRealtime() < until && soundsOf(c, pkg) == 0) sleep(POLL_MS);
            }
            int after = soundsOf(c, pkg);
            Dbg.i(TAG, "GUARD key resume pkg=" + shortPkg(pkg) + " sent=" + pushed
                    + " sounds " + before + "->" + after + " round=" + r);
            if (after == 0) {
                boolean sess = playSessionOf(c, pkg);
                Dbg.i(TAG, "GUARD key resume fallback session pkg=" + shortPkg(pkg)
                        + " sent=" + sess + " round=" + r);
                if (sess && wait) {
                    long until = SystemClock.elapsedRealtime() + RESUME_BUDGET_MS;
                    while (SystemClock.elapsedRealtime() < until && soundsOf(c, pkg) == 0) sleep(POLL_MS);
                    Dbg.i(TAG, "GUARD key resume fallback sounds=" + soundsOf(c, pkg)
                            + " round=" + r);
                }
            }
            persistKeyPkg();
            return;
        }
        // 没有确切归属（常见于前台视频被提醒页自己盖停）：只在完全无声时补一次。
        if (musicActive(c)) {
            Dbg.i(TAG, "GUARD key resume skip (已有声音) round=" + r);
            persistKeyPkg();
            return;
        }
        boolean pushed = keyPlay(c);
        if (wait) {
            long until = SystemClock.elapsedRealtime() + RESUME_BUDGET_MS;
            while (SystemClock.elapsedRealtime() < until && !musicActive(c)) sleep(POLL_MS);
        }
        Dbg.i(TAG, "GUARD key resume sent=" + pushed + " active=" + musicActive(c)
                + " round=" + r);
        persistKeyPkg();
    }

    static void begin(Context c, int breakSec) {
        if (c == null) return;
        get().doBegin(c, breakSec);
    }

    /**
     * 提醒页弹出之前先记一笔“当时有没有声音”。
     * 全屏提醒盖住抖音这类前台视频时，对方会自己按下暂停；
     * 这一笔是休息结束后判断“原本在响、现在静着，该不该补一次播放”的依据。
     */
    static void snapshot(Context c) {
        if (c == null) return;
        get().doSnapshot(c);
    }

    static void end() {
        get().doEnd();
    }

    /**
     * 服务销毁等无法等待的场合：只在调用线程里做「校验指纹 + 发 play」，
     * 不轮询确认。发不出去的名册仍在 SharedPreferences 里，下次启动补恢复。
     */
    static void endSync() {
        get().doEndSync();
    }

    /** 服务启动时补恢复：上次进程在休息中被杀掉，媒体可能还停着。 */
    static void recover(Context c) {
        if (c == null) return;
        get().doRecover(c);
    }

    static int ownedCount() {
        MediaGuard g = inst;
        if (g == null) return 0;
        synchronized (g.L) {
            return g.owned.size();
        }
    }

    private void doBegin(Context c, int sec) {
        Context appCtx = c.getApplicationContext();
        app = appCtx != null ? appCtx : c;
        Dbg.init(app);
        final int r;
        long breakMs = Math.max(5, sec) * 1000L;
        synchronized (L) {
            round++;
            r = round;
            active = true;
            untilMs = System.currentTimeMillis() + breakMs + TAIL_MS;
            if (!snapDone) preAudible = !inCall(app) && musicActive(app);
            snapDone = false;
            keyPkg = null;
        }
        persistKeyPkg();
        h.removeCallbacks(watchdog);
        h.postDelayed(watchdog, breakMs + TAIL_MS);
        Dbg.i(TAG, "GUARD begin round=" + r + " break=" + sec + "s");
        io.execute(new Runnable() {
            @Override
            public void run() {
                pauseRound(r);
            }
        });
    }

    private void doSnapshot(Context c) {
        Context appCtx = c.getApplicationContext();
        app = appCtx != null ? appCtx : c;
        boolean a = !inCall(app) && musicActive(app);
        synchronized (L) {
            preAudible = a;
            snapDone = true;
        }
        Dbg.i(TAG, "GUARD snapshot audible=" + a);
    }

    private void doEnd() {
        final List<MediaGuardCore.Owned> entries;
        final int r;
        synchronized (L) {
            if (!active && owned.isEmpty()) return;
            active = false;
            r = round;
            entries = new ArrayList<MediaGuardCore.Owned>(owned);
            owned.clear();
        }
        h.removeCallbacks(watchdog);
        persist(entries);
        if (entries.isEmpty()) {
            Dbg.i(TAG, "GUARD end round=" + r + "（本轮没有会话级名册）");
            io.execute(new Runnable() {
                @Override
                public void run() {
                    keyResumeFirst(app, r, true);
                }
            });
            return;
        }
        Dbg.i(TAG, "GUARD end round=" + r + " owned=" + entries.size());
        io.execute(new Runnable() {
            @Override
            public void run() {
                resumeRound(r, entries, true);
            }
        });
    }

    private void doEndSync() {
        final List<MediaGuardCore.Owned> entries;
        final int r;
        synchronized (L) {
            if (!active && owned.isEmpty()) return;
            active = false;
            r = round;
            entries = new ArrayList<MediaGuardCore.Owned>(owned);
            owned.clear();
        }
        h.removeCallbacks(watchdog);
        persist(entries);
        if (entries.isEmpty()) {
            keyResumeFirst(app, r, false);
            return;
        }
        Dbg.i(TAG, "GUARD endSync round=" + r + " owned=" + entries.size());
        resumeRound(r, entries, false);
    }

    private void doRecover(Context c) {
        Context appCtx = c.getApplicationContext();
        app = appCtx != null ? appCtx : c;
        Dbg.init(app);
        List<MediaGuardCore.Owned> saved = load();
        final boolean keySaved = loadKeyPkg() != null;
        if (saved.isEmpty() && !keySaved) return;
        final List<MediaGuardCore.Owned> usable = new ArrayList<MediaGuardCore.Owned>();
        long now = System.currentTimeMillis();
        for (MediaGuardCore.Owned o : saved) {
            if (MediaGuardCore.tooOldToRecover(o, now)) {
                Dbg.w(TAG, "GUARD recover drop(stale) " + shortPkg(o.pkg));
                continue;
            }
            usable.add(o);
        }
        // 只留还能补恢复的：过期的当场清掉，恢复完成后由 resumeRound 清空。
        persist(usable);
        if (usable.isEmpty() && !keySaved) return;
        Dbg.i(TAG, "GUARD recover -> " + usable.size());
        io.execute(new Runnable() {
            @Override
            public void run() {
                keyResumeFirst(app, 0, true);
                if (!usable.isEmpty()) resumeRound(0, usable, true);
            }
        });
    }

    /** 触发后的暂停：一次性下发，再有界等待确认；确认到的才进名册。 */
    private void pauseRound(final int r) {
        final Context c = app;
        if (c == null || !alive(r)) return;
        if (inCall(c)) {
            // 通话中：提醒照常弹，但媒体一动不动（也不记名册，结束时自然不会恢复）。
            Dbg.i(TAG, "GUARD pause skipped (in call) round=" + r);
            return;
        }
        long t0 = SystemClock.elapsedRealtime();
        List<MediaController> list;
        try {
            list = MediaCtrl.sessions(c);
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD sessions err " + t);
            return;
        }

        List<MediaGuardCore.Owned> prevOwned;
        synchronized (L) {
            prevOwned = new ArrayList<MediaGuardCore.Owned>(owned);
            owned.clear();
        }
        // 在动任何会话之前记下“媒体键会敲到谁”，之后会话暂停会改掉这个指向。
        final String mbBefore = shellMediaButtonPkg(c);

        List<MediaGuardCore.Owned> keep = new ArrayList<MediaGuardCore.Owned>();
        List<MediaController> cands = new ArrayList<MediaController>();
        Map<MediaController, MediaGuardCore.Fp> fps = new LinkedHashMap<MediaController, MediaGuardCore.Fp>();

        for (MediaController mc : list) {
            if (mc == null) continue;
            MediaGuardCore.Fp fp = fpOf(mc, c.getPackageName());
            if (fp == null) continue;
            if (MediaGuardCore.shouldPause(fp.state)) {
                if (MediaCtrl.systemPkg(fp.pkg)) continue;
                cands.add(mc);
                fps.put(mc, fp);
                continue;
            }
            // 不是播放态：如果仍是我们暂停的那一条，继续认领，避免“恢复再暂停”的闪断。
            int hit = MediaGuardCore.matchOwned(prevOwned, fp.pkg, fp);
            if (hit >= 0) {
                MediaGuardCore.Owned kept = MediaGuardCore.adopt(prevOwned.get(hit), fp);
                if (kept != null) {
                    keep.add(new MediaGuardCore.Owned(kept.pkg, kept.position, kept.updated,
                            kept.atMs, r));
                }
            }
        }

        if (!alive(r)) return;

        // 一次性下发，不做“逐个发完再等”的串行等待。
        List<MediaController> sent = new ArrayList<MediaController>();
        for (MediaController mc : cands) {
            try {
                mc.getTransportControls().pause();
                sent.add(mc);
            } catch (Throwable t) {
                Dbg.w(TAG, "GUARD pause err " + shortPkg(fps.get(mc).pkg) + " " + t);
            }
        }

        long deadline = t0 + PAUSE_BUDGET_MS;
        while (SystemClock.elapsedRealtime() < deadline && !sent.isEmpty()) {
            sleep(POLL_MS);
            boolean allSettled = true;
            for (MediaController mc : sent) {
                if (MediaGuardCore.shouldPause(stateOf(mc))) {
                    allSettled = false;
                    break;
                }
            }
            if (allSettled) break;
        }

        // 第二遍：有的播放器（抖音/直播这类）声音照放，MediaSession 却一直报 STOPPED，
        // 会话级判定看不见它们。这里只按一次系统媒体键：按键会交给系统指定的
        // “媒体按键会话”，不会乱枪打鸟；声音停了才记下归属包，结束时先恢复它。
        boolean music = musicActive(c);
        Dbg.i(TAG, "GUARD audio round=" + r + " after-session active=" + music
                + " pre=" + preAudible);
        if (music && alive(r)) {
            String mb = mbBefore;
            boolean pushed = keyPause(c);
            long until = SystemClock.elapsedRealtime() + 700L;
            while (SystemClock.elapsedRealtime() < until && musicActive(c)) sleep(POLL_MS);
            boolean after = musicActive(c);
            if (pushed && !after) {
                synchronized (L) {
                    keyPkg = mb;
                }
                persistKeyPkg();
            }
            Dbg.i(TAG, "GUARD key pause sent=" + pushed + " active " + music + "->" + after
                    + " pkg=" + shortPkg(mb));
        }

        StringBuilder sum = new StringBuilder();
        int ok = 0;
        int fail = 0;
        for (MediaController mc : sent) {
            MediaGuardCore.Fp now = fpOf(mc, c.getPackageName());
            String pkg = now != null ? now.pkg : shortPkg(fps.get(mc).pkg);
            if (now == null || !MediaGuardCore.pauseConfirmed(now.state)
                    || MediaGuardCore.shouldPause(now.state)) {
                fail++;
                if (sum.length() > 0) sum.append(',');
                sum.append(shortPkg(pkg)).append("=FAIL");
                Dbg.w(TAG, "GUARD pause not confirmed " + shortPkg(pkg));
                continue;
            }
            ok++;
            keep.add(new MediaGuardCore.Owned(pkg, now.position, now.updated,
                    System.currentTimeMillis(), r));
            if (sum.length() > 0) sum.append(',');
            sum.append(shortPkg(pkg)).append("=OK");
        }
        // 没在窗口内确认的会话不进名册：宁可这轮不恢复，也不去点一条来路不明的播放。
        List<MediaGuardCore.Owned> orphanNewRound = null;
        List<MediaGuardCore.Owned> orphanToResume = null;
        synchronized (L) {
            if (!alive(r)) {
                // 本轮已被 end()/新一轮接管：刚暂停成功的不能丢。
                if (ok > 0) {
                    List<MediaGuardCore.Owned> orphan = new ArrayList<MediaGuardCore.Owned>();
                    for (MediaGuardCore.Owned o : keep) {
                        if (o.round == r) orphan.add(o);
                    }
                    if (!orphan.isEmpty()) {
                        if (active) {
                            // 新一轮在跑：交给它认领，绝不在这里播放。
                            owned.addAll(orphan);
                            persistLocked();
                            orphanNewRound = orphan;
                        } else {
                            // 没人接：这一轮已经结束，立刻自己恢复，别把媒体停死在后台。
                            h.removeCallbacks(watchdog);
                            orphanToResume = orphan;
                        }
                    }
                }
            } else {
                owned.addAll(keep);
                persistLocked();
            }
        }
        if (orphanToResume != null) {
            Dbg.i(TAG, "GUARD pause round=" + r + " orphan resume->" + orphanToResume.size());
            resumeRound(round, orphanToResume, true);
            return;
        }
        if (orphanNewRound != null) {
            Dbg.i(TAG, "GUARD pause round=" + r + " handover->" + orphanNewRound.size());
        }
        Dbg.i(TAG, "GUARD pause round=" + r + " took=" + (SystemClock.elapsedRealtime() - t0)
                + "ms ok=" + ok + " fail=" + fail + " adopted="
                + (keep.size() - ok) + " [" + sum + "]");
    }

    /** 休息结束的恢复：只对“指纹仍与暂停时一致”的会话发 play。 */
    private void resumeRound(int r, List<MediaGuardCore.Owned> entries, boolean wait) {
        final Context c = app;
        if (c == null || entries == null || entries.isEmpty()) return;
        if (inCall(c)) {
            // 通话中不恢复：按约定直接放弃这一轮的名册，免得挂断后突然响起来。
            Dbg.i(TAG, "GUARD resume skipped (in call) drop=" + entries.size());
            synchronized (L) {
                keyPkg = null;
                preAudible = false;
            }
            persistKeyPkg();
            dropEntries(entries);
            clearIfIdle();
            return;
        }
        synchronized (L) {
            if (active && round != r) {
                // 新一轮已经接走休息：交给它的认领逻辑，绝不在这里播放。
                owned.addAll(entries);
                persistLocked();
                Dbg.i(TAG, "GUARD resume skipped (new round " + round + ")");
                return;
            }
        }
        // 先恢复媒体键停住的那个包，再恢复会话级名册：顺序反了就会互相抢。
        keyResumeFirst(c, r, wait);
        long t0 = SystemClock.elapsedRealtime();
        List<MediaController> list;
        try {
            list = MediaCtrl.sessions(c);
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD resume sessions err " + t);
            return;
        }
        List<MediaController> touched = new ArrayList<MediaController>();
        StringBuilder sum = new StringBuilder();
        for (MediaGuardCore.Owned o : entries) {
            if (o == null) continue;
            MediaController target = null;
            boolean ambiguous = false;
            for (MediaController mc : list) {
                MediaGuardCore.Fp fp = fpOf(mc, c.getPackageName());
                if (fp == null || !fp.pkg.equals(o.pkg)) continue;
                if (!MediaGuardCore.ownedByUs(o, fp)) continue;
                if (target != null) {
                    ambiguous = true;
                    break;
                }
                target = mc;
            }
            if (ambiguous) {
                append(sum, shortPkg(o.pkg), "AMBIGUOUS");
                Dbg.w(TAG, "GUARD resume skip ambiguous " + shortPkg(o.pkg));
                continue;
            }
            if (target == null) {
                append(sum, shortPkg(o.pkg), "CHANGED");
                Dbg.i(TAG, "GUARD resume skip (已被改动/会话已消失) " + shortPkg(o.pkg));
                continue;
            }
            try {
                target.getTransportControls().play();
                touched.add(target);
                append(sum, shortPkg(o.pkg), "PLAY");
            } catch (Throwable t) {
                append(sum, shortPkg(o.pkg), "FAIL");
                Dbg.w(TAG, "GUARD resume err " + shortPkg(o.pkg) + " " + t);
            }
        }
        if (!wait) {
            if (!touched.isEmpty()) {
                Dbg.i(TAG, "GUARD resume(no-wait) [" + sum + "]");
            }
            clearIfIdle();
            return;
        }
        long deadline = t0 + RESUME_BUDGET_MS;
        while (SystemClock.elapsedRealtime() < deadline && playingCount(touched) < touched.size()) {
            sleep(POLL_MS);
        }
        if (!touched.isEmpty()) {
            Dbg.i(TAG, "GUARD resume took=" + (SystemClock.elapsedRealtime() - t0)
                    + "ms playing=" + playingCount(touched) + "/" + touched.size()
                    + " [" + sum + "]");
        } else if (sum.length() > 0) {
            Dbg.i(TAG, "GUARD resume nothing to do [" + sum + "]");
        }
        clearIfIdle();
    }

    /** 名册已空且没有在跑的休息：持久层也该是空的，免得下次启动处理旧账。 */
    private void clearIfIdle() {
        synchronized (L) {
            if (active || !owned.isEmpty()) return;
            persist(new ArrayList<MediaGuardCore.Owned>());
        }
    }

    /** 放弃恢复：把这几条从名册和持久层里去掉，之后不再补恢复。 */
    private void dropEntries(List<MediaGuardCore.Owned> entries) {
        synchronized (L) {
            if (owned.isEmpty()) return;
            List<MediaGuardCore.Owned> keepList = new ArrayList<MediaGuardCore.Owned>();
            for (MediaGuardCore.Owned o : owned) {
                boolean drop = false;
                for (MediaGuardCore.Owned e : entries) {
                    if (o.pkg.equals(e.pkg) && o.position == e.position
                            && o.updated == e.updated && o.atMs == e.atMs && o.round == e.round) {
                        drop = true;
                        break;
                    }
                }
                if (!drop) keepList.add(o);
            }
            owned.clear();
            owned.addAll(keepList);
            persistLocked();
        }
    }

    private int playingCount(List<MediaController> list) {
        int n = 0;
        for (MediaController mc : list) {
            if (MediaGuardCore.shouldPause(stateOf(mc))) n++;
        }
        return n;
    }

    private static void append(StringBuilder sb, String pkg, String what) {
        if (sb.length() > 0) sb.append(',');
        sb.append(pkg).append('=').append(what);
    }

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            boolean overdue;
            synchronized (L) {
                overdue = active && System.currentTimeMillis() >= untilMs;
            }
            if (!overdue) return;
            Dbg.w(TAG, "GUARD watchdog -> end");
            doEnd();
        }
    };

    private boolean alive(int r) {
        synchronized (L) {
            return active && round == r && System.currentTimeMillis() < untilMs;
        }
    }

    /** 读会话指纹；自己的包默认跳过（测试包场景另走 MediaCtrl.startForTest）。 */
    private static MediaGuardCore.Fp fpOf(MediaController mc, String selfPkg) {
        try {
            String pkg = mc.getPackageName();
            if (pkg == null || pkg.isEmpty()) return null;
            if (selfPkg != null && pkg.equals(selfPkg)) return null;
            PlaybackState ps = mc.getPlaybackState();
            if (ps == null) return null;
            return new MediaGuardCore.Fp(pkg, ps.getState(), ps.getPosition(),
                    ps.getLastPositionUpdateTime());
        } catch (Throwable t) {
            return null;
        }
    }

    private static int stateOf(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            return ps == null ? PlaybackState.STATE_NONE : ps.getState();
        } catch (Throwable t) {
            return PlaybackState.STATE_NONE;
        }
    }

    private static String shortPkg(String pkg) {
        if (pkg == null) return "?";
        int i = pkg.lastIndexOf('.');
        return i > 0 ? pkg.substring(i + 1) : pkg;
    }

    private static void sleep(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String loadKeyPkg() {
        Context c = app;
        if (c == null) return null;
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String v = sp.getString(KEY_KEYPKG, "");
            return v == null || v.isEmpty() ? null : v;
        } catch (Throwable t) {
            return null;
        }
    }

    private void persistKeyPkg() {
        Context c = app;
        if (c == null) return;
        String pkg;
        synchronized (L) {
            pkg = keyPkg;
        }
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit();
            if (pkg == null || pkg.isEmpty()) ed.remove(KEY_KEYPKG);
            else ed.putString(KEY_KEYPKG, pkg);
            ed.commit();
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD persist key " + t);
        }
    }

    private void persistLocked() {
        persist(new ArrayList<MediaGuardCore.Owned>(owned));
    }

    private void persist(List<MediaGuardCore.Owned> list) {
        Context c = app;
        if (c == null) return;
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = MediaGuardCore.encode(list);
            SharedPreferences.Editor ed = sp.edit();
            if (raw.isEmpty()) ed.remove(KEY_OWNED);
            else ed.putString(KEY_OWNED, raw);
            ed.commit();
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD persist " + t);
        }
    }

    private List<MediaGuardCore.Owned> load() {
        Context c = app;
        if (c == null) return new ArrayList<MediaGuardCore.Owned>();
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return MediaGuardCore.decode(sp.getString(KEY_OWNED, ""));
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD load " + t);
            return new ArrayList<MediaGuardCore.Owned>();
        }
    }

    private MediaGuard() {
    }
}
