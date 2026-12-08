package com.eyecare.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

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

    static void begin(Context c, int breakSec) {
        if (c == null) return;
        get().doBegin(c, breakSec);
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
        }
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
            Dbg.i(TAG, "GUARD end round=" + r + "（本轮没有暂停任何会话）");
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
        if (entries.isEmpty()) return;
        Dbg.i(TAG, "GUARD endSync round=" + r + " owned=" + entries.size());
        resumeRound(r, entries, false);
    }

    private void doRecover(Context c) {
        Context appCtx = c.getApplicationContext();
        app = appCtx != null ? appCtx : c;
        Dbg.init(app);
        List<MediaGuardCore.Owned> saved = load();
        if (saved.isEmpty()) return;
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
        if (usable.isEmpty()) return;
        Dbg.i(TAG, "GUARD recover -> " + usable.size());
        io.execute(new Runnable() {
            @Override
            public void run() {
                resumeRound(0, usable, true);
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
