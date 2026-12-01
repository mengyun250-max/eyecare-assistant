package com.eyecare.app;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 借 Shizuku 的 shell 身份看「谁真的在出声」。
 *
 * 普通应用调 AudioManager.getActivePlaybackConfigurations() 拿到的只是匿名副本
 * （anonymizedCopy 把 mClientUid/mClientPid 抹成 -1），所以只能数「有几个播放器」，
 * 判断不了「是不是抖音」。dumpsys audio 是特权视图，shell（uid 2000）能读到每一条：
 *   AudioPlaybackConfiguration piid:22727 … u/pid:10327/6038 state:started attr:… usage=USAGE_MEDIA …
 *
 * UID -> 包名一律走 shell（DeviceCapabilities），不再用 App 自己的
 * PackageManager.getPackagesForUid：它看不到工作资料/分身，还会把共享 UID 展开成一堆包。
 *
 * 本类只做「读」，不做任何输入注入。
 */
class ShellAudio {
    private static final String TAG = "eyecare-shell";
    private static final int SHELL_CAP = 4 * 1024 * 1024;
    private static long lastUnresolvedLog;

    /**
     * 一次 dumpsys audio 的完整快照：
     *  states = 包名 -> (piid -> started/paused/stopped…)
     *  uids   = 包名 -> uid（用于和 flinger 的 uid/pid 对齐）
     *  pids   = 包名 -> 该包所有媒体轨道的 pid（共享 UID 下防止串包）
     *
     * ok=false 表示「这一轮 dumpsys audio 读不到/格式不对」，调用方必须降级（不动作），
     * 不能把空 map 当成「没有媒体在播放」。
     */
    static final class Snapshot {
        final boolean ok;
        final String detail;
        final Map<String, Map<String, String>> states;
        final Map<String, Integer> uids;
        final Map<String, Set<Integer>> pids;
        /** 每包处于 started 的 USAGE_MEDIA 轨道数：区分“静音播放”和“静音游戏/提示音”。 */
        final Map<String, Integer> mediaStarted;
        final int unresolved;

        Snapshot(boolean ok, String detail,
                 Map<String, Map<String, String>> states,
                 Map<String, Integer> uids,
                 Map<String, Set<Integer>> pids,
                 Map<String, Integer> mediaStarted, int unresolved) {
            this.ok = ok;
            this.detail = detail;
            this.states = states == null
                    ? Collections.<String, Map<String, String>>emptyMap() : states;
            this.uids = uids == null
                    ? Collections.<String, Integer>emptyMap() : uids;
            this.pids = pids == null
                    ? Collections.<String, Set<Integer>>emptyMap() : pids;
            this.mediaStarted = mediaStarted == null
                    ? Collections.<String, Integer>emptyMap() : mediaStarted;
            this.unresolved = unresolved;
        }

        Map<String, String> statesOf(String pkg) {
            Map<String, String> m = states.get(pkg);
            return m == null ? Collections.<String, String>emptyMap() : m;
        }

        int uidOf(String pkg) {
            Integer u = uids.get(pkg);
            return u == null ? -1 : u.intValue();
        }

        Set<Integer> pidsOf(String pkg) {
            Set<Integer> s = pids.get(pkg);
            return s == null ? Collections.<Integer>emptySet() : s;
        }

        /** 该包 started 的 USAGE_MEDIA 轨道数（0 表示没有媒体在播）。 */
        int mediaStartedOf(String pkg) {
            Integer n = mediaStarted.get(pkg);
            return n == null ? 0 : n.intValue();
        }

        boolean has(String pkg) {
            return states.containsKey(pkg);
        }
    }

    /** 媒体键归属；ok=false 表示读不到 media_session 的该段（不能误发媒体键）。 */
    static final class MediaButton {
        final boolean ok;
        final String pkg;

        MediaButton(boolean ok, String pkg) {
            this.ok = ok;
            this.pkg = pkg;
        }

        boolean isNull() {
            return ok && pkg == null;
        }
    }

    static Snapshot snapshot(Context c) {
        DeviceCapabilities.beginSnapshot();
        String[] r = exec("dumpsys", "audio");
        if (r == null) return fail("exec failed (no Shizuku?)");
        if ("-1".equals(r[0])) return fail("timeout/denied");
        String out = r[1];
        if (out == null || out.length() < 64) return fail("empty output");
        if (out.length() >= SHELL_CAP - 64) return fail("truncated at 4MB");
        if (out.indexOf("AudioPlaybackConfiguration") < 0
                && out.indexOf("Audio Focus stack entries") < 0
                && out.indexOf("Stream volumes") < 0) {
            return fail("unexpected dumpsys audio format");
        }

        Map<String, Map<String, String>> states = new LinkedHashMap<String, Map<String, String>>();
        Map<String, Integer> uids = new LinkedHashMap<String, Integer>();
        Map<String, Set<Integer>> pids = new LinkedHashMap<String, Set<Integer>>();
        Map<String, Integer> mediaStarted = new LinkedHashMap<String, Integer>();
        Map<String, Integer> pkgUid = new LinkedHashMap<String, Integer>();
        Set<String> ambiguous = new LinkedHashSet<String>();
        List<String> why = new ArrayList<String>(3);
        int tracks = 0;
        int mapped = 0;
        int unresolved = 0;

        String[] lines = out.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!isMedia(line)) continue;
            String state = stateOf(line);
            if (state == null) continue;
            tracks++;
            int at = line.indexOf("u/pid:");
            if (at < 0) {
                unresolved++;
                if (why.size() < 3) why.add("u?/p?");
                continue;
            }
            String rest = line.substring(at + 6);
            int sp = 0;
            while (sp < rest.length() && !Character.isWhitespace(rest.charAt(sp))) sp++;
            String pair = sp > 0 ? rest.substring(0, sp) : rest;
            int slash = pair.indexOf('/');
            if (slash <= 0) {
                unresolved++;
                if (why.size() < 3) why.add("u?/p?");
                continue;
            }
            int uid = num(pair.substring(0, slash));
            int pid = num(pair.substring(slash + 1));
            String piid = piidOf(line);
            if (uid <= 0 || pid <= 0 || piid == null) {
                unresolved++;
                if (why.size() < 3) why.add("u" + uid + "/p" + pid);
                continue;
            }
            String pkg = DeviceCapabilities.pkgFor(uid, pid);
            if (pkg == null || pkg.isEmpty()) {
                unresolved++;
                if (why.size() < 3) why.add("u" + uid + "/p" + pid);
                continue;
            }
            Integer prev = pkgUid.get(pkg);
            if (prev != null && prev.intValue() != uid) {
                // 同名包同时出现在两个用户（如本体 + 分身），无法判断是哪一路在响 -> 整包剔除。
                ambiguous.add(pkg);
                unresolved++;
                continue;
            }
            pkgUid.put(pkg, Integer.valueOf(uid));
            addState(states, pkg, piid, state);
            uids.put(pkg, Integer.valueOf(uid));
            Set<Integer> ps = pids.get(pkg);
            if (ps == null) {
                ps = new LinkedHashSet<Integer>();
                pids.put(pkg, ps);
            }
            ps.add(Integer.valueOf(pid));
            if ("started".equals(state) && line.indexOf("usage=USAGE_MEDIA") >= 0) {
                Integer n = mediaStarted.get(pkg);
                mediaStarted.put(pkg, Integer.valueOf(n == null ? 1 : n.intValue() + 1));
            }
            mapped++;
        }
        for (String pkg : ambiguous) {
            states.remove(pkg);
            uids.remove(pkg);
            pids.remove(pkg);
            mediaStarted.remove(pkg);
        }

        String detail = "ok tracks=" + tracks + " mapped=" + mapped
                + " unresolved=" + unresolved;
        if (!ambiguous.isEmpty()) detail += " ambiguousPkgs=" + ambiguous.size();
        if (!why.isEmpty()) detail += " why=" + join(why);
        if (unresolved > 0) logUnresolved(detail);
        return new Snapshot(true, detail, states, uids, pids, mediaStarted, unresolved);
    }

    private static void logUnresolved(String detail) {
        long now = System.currentTimeMillis();
        if (now - lastUnresolvedLog < 10000L) return;
        lastUnresolvedLog = now;
        Dbg.w(TAG, "uid 映射失败：" + detail + " | " + DeviceCapabilities.describe());
    }

    /**
     * 目标包的全部媒体轨道及状态（piid -> started/paused/stopped…）。
     * 抖音暂停后并不会把轨道全部销毁：视频轨变 paused，另一条常驻轨仍 started。
     * 只看「started 是否为空」会把已暂停误判成仍在播，因此需要状态明细。
     *
     * 返回 null 表示读不到 dumpsys。
     */
    static Map<String, Map<String, String>> trackStates(Context c) {
        Snapshot s = snapshot(c);
        return s.ok ? s.states : null;
    }

    static Map<String, Set<String>> startedTracks(Context c) {
        Map<String, Map<String, String>> all = trackStates(c);
        if (all == null) return null;
        Map<String, Set<String>> map = new LinkedHashMap<String, Set<String>>();
        for (Map.Entry<String, Map<String, String>> e : all.entrySet()) {
            for (Map.Entry<String, String> t : e.getValue().entrySet()) {
                if ("started".equals(t.getValue())) add(map, e.getKey(), t.getKey());
            }
        }
        return map;
    }

    static String stateOf(String line) {
        int at = line.indexOf("state:");
        if (at < 0) return null;
        int end = at + 6;
        while (end < line.length() && !Character.isWhitespace(line.charAt(end))) end++;
        return end > at + 6 ? line.substring(at + 6, end) : null;
    }

    private static void addState(Map<String, Map<String, String>> map, String pkg,
                                 String piid, String state) {
        Map<String, String> m = map.get(pkg);
        if (m == null) {
            m = new LinkedHashMap<String, String>();
            map.put(pkg, m);
        }
        m.put(piid, state);
    }

    /** 只有包名集合的版本（给日志/粗判断用） */
    static Set<String> startedPkgs(Context c) {
        Map<String, Set<String>> m = startedTracks(c);
        if (m == null) return null;
        return new LinkedHashSet<String>(m.keySet());
    }

    /** 结果：{目标 started 轨道数, 全部 started 轨道数}；{-1,-1} 表示读不到 */
    static int[] counts(Context c, String pkg) {
        Map<String, Set<String>> m = startedTracks(c);
        if (m == null) return new int[]{-1, -1};
        int all = 0;
        for (Set<String> s : m.values()) all += s.size();
        Set<String> mine = m.get(pkg);
        return new int[]{mine == null ? 0 : mine.size(), all};
    }

    /** 目标 App 是否真的在出声：1 在播 / 0 没播 / -1 读不到 */
    static int playing(Context c, String pkg) {
        int[] n = counts(c, pkg);
        if (n[0] < 0) return -1;
        return n[0] > 0 ? 1 : 0;
    }

    private static void add(Map<String, Set<String>> map, String pkg, String piid) {
        Set<String> set = map.get(pkg);
        if (set == null) {
            set = new LinkedHashSet<String>();
            map.put(pkg, set);
        }
        set.add(piid);
    }

    private static String piidOf(String line) {
        int at = line.indexOf("piid:");
        if (at < 0) return null;
        int end = at + 5;
        while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
        return end > at + 5 ? line.substring(at + 5, end) : null;
    }

    private static boolean isMedia(String line) {
        return line.indexOf("usage=USAGE_MEDIA") >= 0
                || line.indexOf("usage=USAGE_GAME") >= 0
                || line.indexOf("usage=USAGE_UNKNOWN") >= 0;
    }

    /**
     * 当前 AudioFocus 栈顶的包名；读不到/栈为空返回 null。
     * 只在 P2 用：只有目标自己持有焦点时才请求 GAIN_TRANSIENT，
     * 否则会把后台音乐抢掉——验收里明确不允许误停音乐。
     */
    static String focusOwner(Context c) {
        String[] r = exec("dumpsys", "audio");
        if (r == null || r.length < 2 || "-1".equals(r[0]) || r[1] == null) return null;
        boolean inFocus = false;
        String owner = null;
        String[] lines = r[1].split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!inFocus) {
                if (line.indexOf("Audio Focus stack entries") >= 0) inFocus = true;
                continue;
            }
            if (line.trim().isEmpty()) break;
            int at = line.indexOf("pack: ");
            if (at < 0) continue;
            String rest = line.substring(at + 6);
            int end = rest.indexOf(" --");
            if (end > 0) rest = rest.substring(0, end);
            rest = rest.trim();
            if (!rest.isEmpty()) owner = rest;
        }
        return owner;
    }

    /**
     * 系统当前把媒体键送给哪个包（"Media button session is <pkg>/..."）。
     * ok=false 表示这一轮读不到该段，调用方不能发媒体键；ok=true+pkg=null 表示
     * 系统明确报告 "session is null"（没有可接收媒体键的会话）。
     */
    static MediaButton mediaButton(Context c) {
        String[] r = exec("dumpsys", "media_session");
        if (r == null || r.length < 2) return new MediaButton(false, null);
        if ("-1".equals(r[0])) return new MediaButton(false, null);
        String out = r[1];
        if (out == null || out.length() < 32) return new MediaButton(false, null);
        String marker = "Media button session is ";
        int at = out.indexOf(marker);
        if (at < 0) return new MediaButton(false, null);
        String rest = out.substring(at + marker.length()).trim();
        if (rest.length() == 0) return new MediaButton(false, null);
        int sp = 0;
        while (sp < rest.length() && !Character.isWhitespace(rest.charAt(sp))) sp++;
        String token = sp > 0 ? rest.substring(0, sp) : rest;
        if ("null".equals(token)) return new MediaButton(true, null);
        int slash = token.indexOf('/');
        if (slash > 0) token = token.substring(0, slash);
        if (token.length() == 0) return new MediaButton(false, null);
        if (token.indexOf('.') < 0) return new MediaButton(false, null);
        return new MediaButton(true, token);
    }

    /** 兼容旧调用：读不到或 session=null 都返回 null。 */
    static String mediaButtonPackage(Context c) {
        return mediaButton(c).pkg;
    }

    private static Snapshot fail(String detail) {
        return new Snapshot(false, detail,
                Collections.<String, Map<String, String>>emptyMap(),
                Collections.<String, Integer>emptyMap(),
                Collections.<String, Set<Integer>>emptyMap(),
                Collections.<String, Integer>emptyMap(), 0);
    }

    private static String[] exec(String... cmd) {
        try {
            return Shz.exec(cmd);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        return sb.toString();
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return -1;
        }
    }
}
