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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 媒体暂停/恢复：会话负责“停/播”，dumpsys audio + flinger 负责“谁真的在响”。
 *
 * 与 2.13.323 的严格会话版相比：
 *  - 候选不只看会话状态：抖音/直播这类会话恒报 STOPPED、声音却真在放，
 *    以声音真相为准，把它们也纳入暂停与归属；
 *  - 覆盖层自己把前台视频按停的包（快照有声、暂停起点无声）也记入名册，
 *    休息结束一并恢复，不会出现“视频被提醒页停住后不再自己播”；
 *  - 归属不再只用 PlaybackState 指纹精确相等：会话重建/重报（番茄常 PAUSED→STOPPED）
 *    时，若声音仍停着且只有一条可播会话，按声音归属恢复；仍保留“用户动过就放弃”；
 *  - 会话 pause 对某些播放器（抖音：FeedPlayerSession 恒 STOPPED）不落地时，
 *    只在“逐包声音仍为在播、且 media button session 正是该包”时借 shell 媒体键兜底一次，
 *    归属仍按逐包声音变化判定；恢复同理，绝不恢复没暂停过的包；
 *  - 全部动作在单一工作线程串行执行，新一轮先“认领”上一轮仍停着的会话，
 *    名册落 SharedPreferences，进程被杀后可在 6 小时内补恢复。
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
    /** 本轮用媒体键停住的那个包（按键落到的媒体会话包名）；空串=用键停过但读不到归属。 */
    private String keyPkg;
    /** 音频焦点：只用于“会话看不见但确实在响”的播放器（抖音/直播），松开时释放。 */
    private static android.media.AudioManager.OnAudioFocusChangeListener focusListener;
    private boolean focusHeld;
    /** 覆盖层出现前那一刻还在出声的包（用来区分“覆盖层自己把它停了”和“我们的键停的”）。 */
    private final Set<String> preTracks = new LinkedHashSet<String>();
    /** 快照时刻“声音真在放”的包；覆盖层自己按停的前台视频靠它找回。 */
    private final Set<String> prePlaying = new LinkedHashSet<String>();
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

    private static android.media.AudioManager.OnAudioFocusChangeListener focusListener() {
        if (focusListener != null) return focusListener;
        focusListener = new android.media.AudioManager.OnAudioFocusChangeListener() {
            @Override public void onAudioFocusChange(int f) {
                Dbg.i(TAG, "GUARD focus change=" + f);
            }
        };
        return focusListener;
    }

    /** 抢一次瞬时焦点，让守着焦点却不上报会话的播放器自己停下。 */
    private boolean grabFocus(Context c) {
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            int r = am.requestAudioFocus(focusListener(), android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            boolean got = r == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if (got) focusHeld = true;
            return got;
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD focus err " + t);
            return false;
        }
    }

    /** 释放焦点：不释放的话，恢复后别的播放器会以为“电话还在打”。 */
    private void dropFocus(Context c) {
        if (!focusHeld) return;
        focusHeld = false;
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && focusListener != null) am.abandonAudioFocus(focusListener);
            Dbg.i(TAG, "GUARD focus released");
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD focus release err " + t);
        }
    }

    /** dumpsys audio 里 started 的包集合；读不到返回 null（没有 Shizuku 时）。 */
    private static Set<String> tracks(Context c) {
        try {
            Set<String> s = ShellAudio.startedPkgs(c);
            return s == null ? null : new LinkedHashSet<String>(s);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Set<String> diff(Set<String> before, Set<String> after) {
        if (before == null || after == null) return null;
        Set<String> out = new LinkedHashSet<String>(before);
        out.removeAll(after);
        return out;
    }

    private static String join(Set<String> s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (String p : s) {
            if (sb.length() > 0) sb.append(',');
            sb.append(shortPkg(p));
        }
        return sb.toString();
    }

    /** 诊断用：把“包:会话状态”列出来，定位会话 pause 为什么没落地。 */
    private static String describeSessions(Map<String, List<MediaController>> byPkg) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<MediaController>> e : byPkg.entrySet()) {
            for (MediaController mc : e.getValue()) {
                if (sb.length() > 0) sb.append(',');
                sb.append(shortPkg(e.getKey())).append(':').append(stateOf(mc));
            }
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    /**
     * 借 shell 的媒体键（cmd media_session dispatch）。返回是否真的执行成功。
     * 只作用于当前 media button session，调用方必须先核对 ShellAudio.mediaButton() 的包，
     * 否则会误停/误起别的应用。
     */
    private static boolean shellKey(String key) {
        if (!Shz.available() || !Shz.granted()) return false;
        try {
            String[] r = Shz.exec("cmd", "media_session", "dispatch", key);
            if (r == null || r.length < 1) return false;
            boolean ok = "0".equals(r[0]);
            if (!ok) {
                Dbg.w(TAG, "GUARD shell key " + key + " code=" + r[0]
                        + " out=" + (r.length > 1 ? r[1] : ""));
            }
            return ok;
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD shell key err " + t);
            return false;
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
     * 升级兼容：旧版本用全局媒体键停住的包记在 keyPkg 里。
     * 本版起不再用媒体键做归属，只在读到旧账时按原样补一次；没有归属就不动作。
     */
    private void keyResumeFirst(Context c, int r, boolean wait) {
        if (c == null) return;
        String pkg;
        synchronized (L) {
            pkg = keyPkg;
            keyPkg = null;
        }
        if (pkg == null || pkg.isEmpty()) return;
        if (inCall(c)) {
            Dbg.i(TAG, "GUARD key resume skip (in call) round=" + r);
            persistKeyPkg();
            return;
        }
        int before = soundsOf(c, pkg);
        if (before == 1) {
            // 已经自己在响：不再按，避免把它按停。
            Dbg.i(TAG, "GUARD key resume skip pkg=" + shortPkg(pkg)
                    + " sounds=" + before + " round=" + r);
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
            snapDone = false;
            // 注意：prePlaying 是 showNow 之前 snapshot 的快照，不能在 begin 里清掉，
            // 否则“覆盖层自己按停的前台视频”就丢了归属、结束时不会恢复。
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
            prePlaying.clear();
            snapDone = true;
        }
        Dbg.i(TAG, "GUARD snapshot audible=" + a);
        io.execute(new Runnable() {
            @Override
            public void run() {
                Truth t = readTruth(null);
                Set<String> s;
                Set<String> playing = new LinkedHashSet<String>();
                if (t != null) {
                    s = new LinkedHashSet<String>(t.snap.states.keySet());
                    for (String p : t.snap.states.keySet()) {
                        if (t.playing(p)) playing.add(p);
                    }
                } else {
                    s = tracks(app);
                }
                if (s == null) return;
                synchronized (L) {
                    preTracks.clear();
                    preTracks.addAll(s);
                    prePlaying.clear();
                    prePlaying.addAll(playing);
                }
                Dbg.i(TAG, "GUARD tracks pre=" + join(s)
                        + " audio-playing=" + join(playing));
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
            // 没有确认停住的媒体：此时发全局 PLAY 属于“恢复我们没暂停过的东西”，
            // 只会把用户本想保持安静的视频放起来，直接什么都不做。
            Dbg.i(TAG, "GUARD end round=" + r + "（本轮没有会话级名册）");
            dropFocus(app);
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
            dropFocus(app);
            Dbg.i(TAG, "GUARD endSync round=" + r + "（本轮没有会话级名册）");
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

    /** 一次 dumpsys audio + flinger 的“声音真相”，同轮多个包共享，避免重复跑命令。 */
    private static final class Truth {
        final ShellAudio.Snapshot snap;
        final PlaybackProbe.Flinger fl;
        final Map<String, PlaybackProbe.Info> infos =
                new LinkedHashMap<String, PlaybackProbe.Info>();

        Truth(ShellAudio.Snapshot snap, PlaybackProbe.Flinger fl) {
            this.snap = snap;
            this.fl = fl;
        }

        PlaybackProbe.Info of(String pkg) {
            if (pkg == null || pkg.isEmpty()) return null;
            if (infos.containsKey(pkg)) return infos.get(pkg);
            PlaybackProbe.Info i = PlaybackProbe.probeWithFlinger(pkg, snap, fl);
            infos.put(pkg, i);
            return i;
        }

        boolean playing(String pkg) {
            PlaybackProbe.Info i = of(pkg);
            return i != null && i.isPlaying();
        }

        boolean known(String pkg) {
            PlaybackProbe.Info i = of(pkg);
            return i != null && i.state != PlaybackProbe.State.UNKNOWN;
        }

        int playingCount(Collection<String> pkgs) {
            int n = 0;
            if (pkgs == null) return 0;
            for (String p : pkgs) {
                if (playing(p)) n++;
            }
            return n;
        }
    }

    /**
     * 读一次声音真相。读不到（无 Shizuku / dumpsys 失败 / flingerUNKNOWN）返回 null，
     * 调用方退回纯会话逻辑；绝不把“读不到”当成“没在播”。
     */
    private Truth readTruth(Collection<String> extra) {
        Context c = app;
        if (c == null) return null;
        ShellAudio.Snapshot snap = ShellAudio.snapshot(c);
        if (snap == null || !snap.ok) return null;
        PlaybackProbe.Flinger fl = PlaybackProbe.flingerRead();
        Truth t = new Truth(snap, fl);
        Set<String> pkgs = new LinkedHashSet<String>(snap.states.keySet());
        if (extra != null) pkgs.addAll(extra);
        for (String p : pkgs) t.of(p);
        return t;
    }

    /** 目标里是否还有真在放声音的包（跳过只认领、不按键的 adoptOnly）。 */
    private static boolean anyPlaying(Truth t, Collection<String> pkgs, Set<String> skip) {
        if (t == null || pkgs == null) return false;
        for (String p : pkgs) {
            if (skip != null && skip.contains(p)) continue;
            if (t.known(p) && t.playing(p)) return true;
        }
        return false;
    }

    /** 会话能否接受 play、且此刻不在播放（恢复候选的门槛）。 */
    private static boolean hasPlay(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            return ps != null
                    && (ps.getActions() & PlaybackState.ACTION_PLAY) != 0
                    && !MediaGuardCore.shouldPause(ps.getState());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 从同包会话里挑“恢复时该点的那一条”：能播、不在播、唯一；
     * 多条可播时只认“唯一 PAUSED”，其余一律放弃（宁可不恢复，不许点错）。
     */
    private static MediaController pickResumeTarget(List<MediaController> arr, String selfPkg) {
        if (arr == null || arr.isEmpty()) return null;
        List<MediaController> playable = new ArrayList<MediaController>();
        for (MediaController mc : arr) {
            if (mc == null) continue;
            if (!hasPlay(mc)) continue;
            if (fpOf(mc, selfPkg) == null) continue;
            playable.add(mc);
        }
        if (playable.size() == 1) return playable.get(0);
        MediaController paused = null;
        for (MediaController mc : playable) {
            if (stateOf(mc) != PlaybackState.STATE_PAUSED) continue;
            if (paused != null) return null;
            paused = mc;
        }
        return paused;
    }

    /** 触发后的暂停：会话负责停，声音负责归属；确认不到就只计失败、不进名册。 */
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
        Set<String> preCopy;
        Set<String> prePlayCopy;
        synchronized (L) {
            prevOwned = new ArrayList<MediaGuardCore.Owned>(owned);
            owned.clear();
            preCopy = new LinkedHashSet<String>(preTracks);
            prePlayCopy = new LinkedHashSet<String>(prePlaying);
        }

        Map<String, List<MediaController>> byPkg =
                new LinkedHashMap<String, List<MediaController>>();
        for (MediaController mc : list) {
            if (mc == null) continue;
            MediaGuardCore.Fp fp = fpOf(mc, c.getPackageName());
            if (fp == null) continue;
            if (MediaCtrl.systemPkg(fp.pkg)) continue;
            List<MediaController> arr = byPkg.get(fp.pkg);
            if (arr == null) {
                arr = new ArrayList<MediaController>();
                byPkg.put(fp.pkg, arr);
            }
            arr.add(mc);
        }

        // 声音真相：抖音/直播这类会话恒报 STOPPED、声音却真在放，只看会话会漏掉。
        // 覆盖层已经显示，先把“快照时有声、此刻无声”的挑出来：那是提醒页自己按停的。
        Truth at = readTruth(byPkg.keySet());
        Set<String> playingAt = new LinkedHashSet<String>();
        if (at != null) {
            for (String p : byPkg.keySet()) {
                if (at.playing(p)) playingAt.add(p);
            }
        }
        Set<String> overlayStopped = diff(prePlayCopy, playingAt);
        Dbg.i(TAG, "GUARD tracks at-pause-start="
                + join(at != null ? at.snap.states.keySet() : tracks(c))
                + " audio-playing=" + join(playingAt)
                + " pre-audio=" + join(prePlayCopy)
                + " overlay-self-stopped=" + join(overlayStopped));

        // 通知监听里根本看不到会话、但声音真在放的包（抖音这类）也必须进目标；
        // 否则整轮只会对数得上的会话动手，它反而被漏掉。
        Set<String> extraPkgs = new LinkedHashSet<String>();
        for (String p : playingAt) {
            if (!byPkg.containsKey(p)) extraPkgs.add(p);
        }
        for (String p : prePlayCopy) {
            if (!byPkg.containsKey(p) && !playingAt.contains(p)) extraPkgs.add(p);
        }
        if (!extraPkgs.isEmpty()) Dbg.i(TAG, "GUARD pause no-session pkgs=" + join(extraPkgs));

        List<MediaController> sent = new ArrayList<MediaController>();
        Map<MediaController, MediaGuardCore.Fp> fps =
                new LinkedHashMap<MediaController, MediaGuardCore.Fp>();
        Set<String> targetPkgs = new LinkedHashSet<String>();
        targetPkgs.addAll(extraPkgs);
        List<MediaGuardCore.Owned> keep = new ArrayList<MediaGuardCore.Owned>();
        Set<String> adopted = new LinkedHashSet<String>();

        Set<String> adoptOnly = new LinkedHashSet<String>();
        for (Map.Entry<String, List<MediaController>> e : byPkg.entrySet()) {
            String pkg = e.getKey();
            boolean audible = playingAt.contains(pkg);
            boolean want = audible || prePlayCopy.contains(pkg);
            boolean sessionPlaying = false;
            for (MediaController mc : e.getValue()) {
                MediaGuardCore.Fp fp = fpOf(mc, c.getPackageName());
                if (fp == null) continue;
                if (MediaGuardCore.shouldPause(fp.state)) {
                    want = true;
                    sessionPlaying = true;
                    continue;
                }
                // 不是播放态：如果仍是我们暂停的那一条，继续认领，避免“恢复再暂停”的闪断。
                if (adopted.contains(pkg)) continue;
                int hit = MediaGuardCore.matchOwned(prevOwned, fp.pkg, fp);
                if (hit >= 0) {
                    MediaGuardCore.Owned kept = MediaGuardCore.adopt(prevOwned.get(hit), fp);
                    if (kept != null) {
                        keep.add(new MediaGuardCore.Owned(kept.pkg, kept.position, kept.updated,
                                kept.atMs, r));
                        adopted.add(pkg);
                    }
                }
            }
            if (!want) continue;
            targetPkgs.add(pkg);
            if (!audible && !sessionPlaying) {
                // 覆盖层已经把前台视频盖停（快照有声、此刻无声）：只认领，绝不再点一次 pause。
                // 部分播放器（抖音实测）把任何媒体键都当成“切换”，再点会把视频放起来。
                adoptOnly.add(pkg);
                continue;
            }
            for (MediaController mc : e.getValue()) {
                MediaGuardCore.Fp fp = fpOf(mc, c.getPackageName());
                if (fp == null) continue;
                try {
                    mc.getTransportControls().pause();
                    sent.add(mc);
                    fps.put(mc, fp);
                } catch (Throwable t) {
                    Dbg.w(TAG, "GUARD pause err " + shortPkg(fp.pkg) + " " + t);
                }
            }
        }

        // 没有会话的包：快照有声、此刻无声的也按“覆盖层自己停的”认领，绝不再发键。
        for (String p : extraPkgs) {
            if (!playingAt.contains(p)) adoptOnly.add(p);
        }

        // 本轮重新记账的目标包不要保留上一轮的认领，否则同名两条会在恢复时判歧义。
        List<MediaGuardCore.Owned> keptPrev = new ArrayList<MediaGuardCore.Owned>();
        for (MediaGuardCore.Owned o : keep) {
            if (!targetPkgs.contains(o.pkg)) keptPrev.add(o);
        }
        Dbg.i(TAG, "GUARD pause sessions=" + describeSessions(byPkg)
                + " target=" + join(targetPkgs) + " sent=" + sent.size());
        ShellAudio.MediaButton mbEnv = ShellAudio.mediaButton(c);
        Dbg.i(TAG, "GUARD pause env mb="
                + (mbEnv == null ? "null" : (mbEnv.ok ? shortPkg(mbEnv.pkg) : "unreadable"))
                + " focus=" + shortPkg(ShellAudio.focusOwner(c)));

        if (!alive(r)) return;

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

        // 暂停是否落地只认声音：会话状态可能还是 STOPPED 而声音已经停了（抖音），
        // 也可能会话已 PAUSED 而声音还在放（缓冲/回调没落到音频）。
        // 快照读不到也再读一次，不能用“会话状态”假装确认（抖音 STOPPED 会假成功）。
        // 会话 pause 落到声音有延迟（抖音 0.4~2s）：先给声音一段收敛时间再决定要不要按键，
        // 免得“其实已经停了”还被按一下，把抖音这种切换语义的播放器重新点起来。
        Truth after = readTruth(targetPkgs);
        long settleUntil = SystemClock.elapsedRealtime() + 1200;
        while (after != null && anyPlaying(after, targetPkgs, adoptOnly)
                && SystemClock.elapsedRealtime() < settleUntil) {
            sleep(120);
            after = readTruth(targetPkgs);
        }
        boolean keyedAny = false;
        if (after != null && Shz.available() && Shz.granted()) {
            // 会话 pause 没落到声音（抖音的 FeedPlayerSession 会吞掉 TransportControls.pause）：
            // 只在逐包声音仍为在播、且当前 media button session 正是该包时，借 shell 媒体键兜底。
            // 抖音媒体键是“切换”语义：实测间隔 600ms 连发两下 pause，会把刚停住的视频又点起来
            // （22:26 手工探针：pause→停，再 pause→放）。因此同一包每轮只发一次，发完等它落地。
            Set<String> keyed = new LinkedHashSet<String>();
            for (int attempt = 0; attempt < 3; attempt++) {
                Set<String> still = new LinkedHashSet<String>();
                for (String pkg : targetPkgs) {
                    if (adoptOnly.contains(pkg)) continue;
                    if (after.known(pkg) && after.playing(pkg)) still.add(pkg);
                }
                if (still.isEmpty()) break;
                ShellAudio.MediaButton mb = ShellAudio.mediaButton(c);
                if (mb == null || !mb.ok || mb.pkg == null || !still.contains(mb.pkg)) {
                    Dbg.i(TAG, "GUARD shell key pause skip mb="
                            + (mb == null ? "null" : (mb.ok ? String.valueOf(mb.pkg) : "unreadable")));
                    break;
                }
                if (keyed.contains(mb.pkg)) {
                    Dbg.i(TAG, "GUARD shell key pause dup " + shortPkg(mb.pkg) + " 不再按");
                    break;
                }
                boolean pushed = shellKey("pause");
                Dbg.i(TAG, "GUARD shell key pause mb=" + shortPkg(mb.pkg) + " sent=" + pushed
                        + " keyed=" + keyed.size());
                if (!pushed) break;
                keyed.add(mb.pkg);
                keyedAny = true;
                // 按键后按声音轮询落地，不固定死等：抖音一般 0.3~0.5s 就停住。
                long until = SystemClock.elapsedRealtime() + 1600;
                sleep(180);
                after = readTruth(targetPkgs);
                while (after != null && anyPlaying(after, targetPkgs, adoptOnly)
                        && SystemClock.elapsedRealtime() < until) {
                    sleep(140);
                    after = readTruth(targetPkgs);
                }
                if (after == null) break;
            }
            if (keyedAny && after != null) {
                // 按键后音频状态有延迟，确认前再给一小段稳定期。
                sleep(150);
                after = readTruth(targetPkgs);
            }
        }

        StringBuilder sum = new StringBuilder();
        int ok = 0;
        int fail = 0;
        long nowMs = System.currentTimeMillis();
        List<MediaGuardCore.Owned> keep2 = new ArrayList<MediaGuardCore.Owned>(keptPrev);
        for (String pkg : targetPkgs) {
            boolean paused;
            if (after != null) {
                if (!after.known(pkg)) {
                    fail++;
                    append(sum, shortPkg(pkg), "AUDIO?");
                    Dbg.w(TAG, "GUARD pause audio unknown " + shortPkg(pkg)
                            + (adoptOnly.contains(pkg) ? " (adopt)" : ""));
                    continue;
                }
                paused = !after.playing(pkg);
            } else {
                // 没有 shell（只有通知使用权）时读不到声音，只能退回会话状态。
                paused = true;
                List<MediaController> arr = byPkg.get(pkg);
                if (arr != null) {
                    for (MediaController mc : arr) {
                        int st = stateOf(mc);
                        if (MediaGuardCore.shouldPause(st)
                                || !MediaGuardCore.pauseConfirmed(st)) {
                            paused = false;
                            break;
                        }
                    }
                }
            }
            if (!paused) {
                fail++;
                append(sum, shortPkg(pkg), "FAIL");
                Dbg.w(TAG, "GUARD pause not confirmed " + shortPkg(pkg));
                continue;
            }
            MediaController best = pickResumeTarget(byPkg.get(pkg), c.getPackageName());
            MediaGuardCore.Fp bestFp = best != null ? fpOf(best, c.getPackageName()) : null;
            if (bestFp != null) {
                keep2.add(new MediaGuardCore.Owned(pkg, bestFp.position, bestFp.updated, nowMs, r));
            } else {
                // 没有可信会话指纹（抖音这类恒 STOPPED、或同包多会话）：
                // 用 AUDIO_ONLY 标记“按声音归属”，恢复时再挑唯一可播的会话。
                keep2.add(new MediaGuardCore.Owned(pkg, 0L, MediaGuardCore.AUDIO_ONLY, nowMs, r));
            }
            ok++;
            append(sum, shortPkg(pkg), "OK");
        }

        List<MediaGuardCore.Owned> orphanNewRound = null;
        List<MediaGuardCore.Owned> orphanToResume = null;
        synchronized (L) {
            if (!alive(r)) {
                // 本轮已被 end()/新一轮接管：刚暂停成功的不能丢。
                if (ok > 0) {
                    List<MediaGuardCore.Owned> orphan = new ArrayList<MediaGuardCore.Owned>();
                    for (MediaGuardCore.Owned o : keep2) {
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
                owned.addAll(keep2);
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
                + (keep2.size() - ok) + " audio="
                + (after != null ? after.playingCount(targetPkgs) : -1)
                + " [" + sum + "]");
    }

    /** 休息结束的恢复：优先“声音仍停着 + 会话没被用户动过”的那一条。 */
    private void resumeRound(int r, List<MediaGuardCore.Owned> entries, boolean wait) {
        dropFocus(app);
        final Context c = app;
        if (c == null || entries == null || entries.isEmpty()) return;
        if (inCall(c)) {
            // 通话中不恢复：按约定直接放弃这一轮的名册，免得挂断后突然响起来。
            Dbg.i(TAG, "GUARD resume skipped (in call) drop=" + entries.size());
            synchronized (L) {
                keyPkg = null;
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
        // 旧版本写过 keyPkg（全局键停住的包）；升级后仍按旧账补一次，本版自己不再发全局键。
        if (loadKeyPkg() != null) keyResumeFirst(c, r, wait);
        long t0 = SystemClock.elapsedRealtime();
        List<MediaController> list;
        try {
            list = MediaCtrl.sessions(c);
        } catch (Throwable t) {
            Dbg.w(TAG, "GUARD resume sessions err " + t);
            return;
        }
        Set<String> pkgs = new LinkedHashSet<String>();
        for (MediaGuardCore.Owned o : entries) {
            if (o != null && !o.pkg.isEmpty()) pkgs.add(o.pkg);
        }
        Truth before = readTruth(pkgs);

        List<MediaController> touched = new ArrayList<MediaController>();
        Set<String> attempted = new LinkedHashSet<String>();
        StringBuilder sum = new StringBuilder();
        for (MediaGuardCore.Owned o : entries) {
            if (o == null || o.pkg.isEmpty()) continue;
            if (before != null && before.known(o.pkg) && before.playing(o.pkg)) {
                // 用户/应用自己在休息里恢复了：不要再点一次。
                append(sum, shortPkg(o.pkg), "ALREADY");
                continue;
            }
            List<MediaController> cands = new ArrayList<MediaController>();
            for (MediaController mc : list) {
                MediaGuardCore.Fp fp = fpOf(mc, c.getPackageName());
                if (fp == null || !fp.pkg.equals(o.pkg)) continue;
                if (!hasPlay(mc)) continue;
                cands.add(mc);
            }
            MediaController target = null;
            boolean ambiguous = false;
            for (MediaController mc : cands) {
                MediaGuardCore.Fp fp = fpOf(mc, c.getPackageName());
                if (MediaGuardCore.resumeMatch(o, fp)) {
                    if (target != null) {
                        ambiguous = true;
                        break;
                    }
                    target = mc;
                }
            }
            if (ambiguous) {
                append(sum, shortPkg(o.pkg), "AMBIGUOUS");
                Dbg.w(TAG, "GUARD resume skip ambiguous " + shortPkg(o.pkg));
                continue;
            }
            if (target == null && cands.size() == 1) {
                // 会话在休息期间被系统重建/重报（番茄暂停后常从 PAUSED 变 STOPPED），
                // 指纹对不上但只有一条可播会话、且声音确实停着：按声音归属恢复。
                target = cands.get(0);
                Dbg.i(TAG, "GUARD resume relaxed " + shortPkg(o.pkg));
            }
            if (target == null && o.updated == MediaGuardCore.AUDIO_ONLY && !cands.isEmpty()) {
                // 声音归属：优先挑唯一一条报 STOPPED 的会话（抖音恒 STOPPED），否则唯一候选。
                for (MediaController mc : cands) {
                    if (stateOf(mc) != PlaybackState.STATE_STOPPED) continue;
                    if (target != null) {
                        ambiguous = true;
                        break;
                    }
                    target = mc;
                }
                if (!ambiguous && target == null && cands.size() == 1) target = cands.get(0);
            }
            if (ambiguous) {
                append(sum, shortPkg(o.pkg), "AMBIGUOUS");
                Dbg.w(TAG, "GUARD resume skip ambiguous " + shortPkg(o.pkg));
                continue;
            }
            if (target == null && o.updated == MediaGuardCore.AUDIO_ONLY && cands.isEmpty()) {
                // 抖音这类会话在暂停后可能从列表消失：仍按“声音归属”记为待恢复，
                // 后面只有 media button session 恰好是这个包时才发 shell 播放键。
                attempted.add(o.pkg);
            }
            if (target == null) {
                append(sum, shortPkg(o.pkg), cands.isEmpty() ? "NO_SESSION" : "CHANGED");
                Dbg.i(TAG, "GUARD resume skip (已被改动/会话已消失) " + shortPkg(o.pkg));
                continue;
            }
            attempted.add(o.pkg);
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
            if (sum.length() > 0) {
                Dbg.i(TAG, "GUARD resume(no-wait) [" + sum + "]");
            }
            clearIfIdle();
            return;
        }
        long deadline = t0 + RESUME_BUDGET_MS;
        while (SystemClock.elapsedRealtime() < deadline && playingCount(touched) < touched.size()) {
            sleep(POLL_MS);
        }
        Truth after = readTruth(pkgs);
        // 会话 play 仍未落到声音、或抖音这类根本没有可用会话的：只在 media button session
        // 正好是目标包时发一次 shell 播放键，并重读声音确认；绝不按当前焦点乱恢复。
        if (after != null && Shz.available() && Shz.granted()) {
            for (String pkg : attempted) {
                if (!pkgs.contains(pkg)) continue;
                if (after.known(pkg) && after.playing(pkg)) continue;
                ShellAudio.MediaButton mb = ShellAudio.mediaButton(c);
                if (mb == null || !mb.ok || mb.pkg == null || !mb.pkg.equals(pkg)) {
                    Dbg.i(TAG, "GUARD shell key play skip pkg=" + shortPkg(pkg) + " mb="
                            + (mb == null ? "null" : (mb.ok ? String.valueOf(mb.pkg) : "unreadable")));
                    continue;
                }
                boolean pushed = shellKey("play");
                Dbg.i(TAG, "GUARD shell key play pkg=" + shortPkg(pkg) + " sent=" + pushed);
                if (!pushed) continue;
                sleep(700);
                after = readTruth(pkgs);
                if (after == null) break;
            }
        }
        int audio = after != null ? after.playingCount(pkgs) : -1;
        if (!touched.isEmpty()) {
            Dbg.i(TAG, "GUARD resume took=" + (SystemClock.elapsedRealtime() - t0)
                    + "ms playing=" + playingCount(touched) + "/" + touched.size()
                    + " audio=" + audio + "/" + pkgs.size() + " [" + sum + "]");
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
