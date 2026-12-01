package com.eyecare.app;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨设备的 shell 能力探测 + UID/pid -> 包名解析。
 *
 * 不能再用 App 自己的 PackageManager.getPackagesForUid()：
 *  - 它只看本应用“可见”的包，工作资料/分身/部分系统包会缺失；
 *  - 共享 UID（如 uid 1000 挂了 60+ 个系统包）会把一条媒体轨算到一堆包头上。
 *
 * 这里统一走 shell：
 *  - `pm list users` 拿用户列表；`pm list packages -U` 按用户建 UID->包名索引；
 *  - 共享 UID 再用 pid -> 进程名（ps / /proc/<pid>/cmdline）收敛到唯一包；
 *  - 用户 666(XSpace) 这类 shell 列不到的用户，一律返回 null（调用方记 UNKNOWN），
 *    绝不能拿同 appId 的 User 0 包名顶替。
 *
 * 所有解析都只认严格行格式，错误行（pm 的 Error: ...）自然被忽略。
 */
final class DeviceCapabilities {
    private static final String TAG = "eyecare-devcap";

    private static final long UID_TTL_MS = 120000L;   // 索引缓存 2 分钟
    private static final long UID_RETRY_MS = 15000L;  // 失败后 15s 内不重复扫
    private static final long PS_TTL_MS = 8000L;
    private static final int MAX_USERS = 4;
    private static final int MAX_PROC_LOOKUPS = 4;
    private static final int SHELL_CAP = 4 * 1024 * 1024;

    private static final Pattern PKG_LINE =
            Pattern.compile("(?m)^package:(\\S+)\\s+uid:(\\d+)\\s*$");
    private static final Pattern USER_LINE =
            Pattern.compile("UserInfo\\{(\\d+):");

    private static final Object L = new Object();

    private static Map<Integer, Set<String>> uidPkgs = Collections.emptyMap();
    private static Map<String, Set<Integer>> pkgUids = Collections.emptyMap();
    private static Set<Integer> knownUsers = new LinkedHashSet<Integer>();
    private static Set<Integer> deniedUsers = new LinkedHashSet<Integer>();
    private static boolean uidLoaded;
    private static long uidAt;
    private static long uidRetryAt;
    private static String uidDetail = "not loaded";
    private static boolean uidBuilding;

    private static Map<Integer, String> psNames = Collections.emptyMap();
    private static long psAt;
    private static boolean psLoaded;
    private static String psDetail = "not loaded";
    private static boolean psBuilding;

    private static final Map<Integer, String> procNames = new LinkedHashMap<Integer, String>();
    private static final Map<Integer, Long> procMissAt = new LinkedHashMap<Integer, Long>();
    private static int procTries;

    private DeviceCapabilities() {
    }

    static boolean shellReady() {
        try {
            return Shz.available() && Shz.granted();
        } catch (Throwable t) {
            return false;
        }
    }

    static void beginSnapshot() {
        synchronized (L) {
            procTries = 0;
        }
    }

    static String describe() {
        boolean shell;
        try {
            shell = Shz.available() && Shz.granted();
        } catch (Throwable t) {
            shell = false;
        }
        String u;
        String p;
        synchronized (L) {
            u = uidDetail;
            p = psDetail;
        }
        return "shell=" + (shell ? "ok" : "no")
                + " uidmap=" + u
                + " ps=" + p;
    }

    /**
     * UID->包名索引当前是否可用。供媒体暂停能力检测使用，不额外触发 pm；
     * 需要强制刷新时调用方先 {@link #ensureUidMap(boolean)}。
     */
    static boolean uidMapReady() {
        ensureUidMap(false);
        synchronized (L) {
            return uidLoaded && uidPkgs != null && !uidPkgs.isEmpty();
        }
    }

    /** 索引状态描述，用于能力检测原因展示。 */
    static String uidMapDetail() {
        ensureUidMap(false);
        synchronized (L) {
            return uidDetail;
        }
    }

    /**
     * 建/刷新 UID->包名索引。force=true 时忽略 2 分钟 TTL，但仍受 15s 重试窗口约束，
     * 避免异常机型上每条轨道都触发一次 pm。
     */
    static void ensureUidMap(boolean force) {
        long now = System.currentTimeMillis();
        synchronized (L) {
            if (uidBuilding) return;
            if (!force) {
                if (uidLoaded && now - uidAt < UID_TTL_MS) return;
                if (now < uidRetryAt) return;
            }
            uidBuilding = true;
            uidRetryAt = now + UID_RETRY_MS;
        }
        try {
            if (!shellReady()) {
                synchronized (L) {
                    uidDetail = "shell unavailable";
                }
                return;
            }
            buildUidMap();
        } finally {
            synchronized (L) {
                uidBuilding = false;
                uidAt = System.currentTimeMillis();
            }
        }
    }

    private static void buildUidMap() {
        Set<Integer> users = new LinkedHashSet<Integer>();
        users.add(0);
        String usersOut = execRaw("pm", "list", "users");
        Set<Integer> parsed = usersOut == null
                ? Collections.<Integer>emptySet() : parseUsers(usersOut);
        for (Integer u : parsed) {
            if (u == null || u < 0) continue;
            if (users.size() >= MAX_USERS) break;
            users.add(u);
        }

        Map<Integer, Set<String>> byUid = new LinkedHashMap<Integer, Set<String>>();
        Map<String, Set<Integer>> byPkg = new LinkedHashMap<String, Set<Integer>>();
        Set<Integer> denied = new LinkedHashSet<Integer>();
        StringBuilder err = new StringBuilder();
        int pkgs = 0;
        for (Integer u : users) {
            String out;
            if (u == 0) {
                out = execRaw("pm", "list", "packages", "-U");
            } else {
                out = execRaw("pm", "list", "packages", "--user", String.valueOf(u), "-U");
            }
            Map<Integer, Set<String>> m = parsePackages(out);
            if (m.isEmpty()) {
                if (u != 0) denied.add(u);
                if (err.length() < 60) err.append("user").append(u).append("=0 ");
                continue;
            }
            for (Map.Entry<Integer, Set<String>> e : m.entrySet()) {
                Set<String> dst = byUid.get(e.getKey());
                if (dst == null) {
                    dst = new LinkedHashSet<String>();
                    byUid.put(e.getKey(), dst);
                }
                for (String pkg : e.getValue()) {
                    dst.add(pkg);
                    Set<Integer> us = byPkg.get(pkg);
                    if (us == null) {
                        us = new LinkedHashSet<Integer>();
                        byPkg.put(pkg, us);
                    }
                    us.add(e.getKey());
                    pkgs++;
                }
            }
        }

        String detail;
        if (byUid.isEmpty()) {
            detail = "failed " + (err.length() == 0 ? "(no packages)" : err.toString().trim());
        } else {
            detail = "ok users=" + joinInts(users) + " pkgs=" + pkgs;
            if (!denied.isEmpty()) detail += " denied=" + joinInts(denied);
        }
        synchronized (L) {
            uidPkgs = byUid;
            pkgUids = byPkg;
            knownUsers = users;
            deniedUsers = denied;
            uidLoaded = !byUid.isEmpty();
            uidDetail = detail;
        }
    }

    /** 纯解析：只认 `package:<name> uid:<n>` 行；错误行/空行忽略。package-private 便于单测。 */
    static Map<Integer, Set<String>> parsePackages(String out) {
        Map<Integer, Set<String>> map = new LinkedHashMap<Integer, Set<String>>();
        if (out == null) return map;
        Matcher m = PKG_LINE.matcher(out);
        while (m.find()) {
            String pkg = m.group(1);
            int uid;
            try {
                uid = Integer.parseInt(m.group(2));
            } catch (Throwable t) {
                continue;
            }
            if (uid <= 0 || pkg == null || pkg.isEmpty()) continue;
            Set<String> set = map.get(uid);
            if (set == null) {
                set = new LinkedHashSet<String>();
                map.put(uid, set);
            }
            set.add(pkg);
        }
        return map;
    }

    /** 纯解析：`UserInfo{0:...}` / `UserInfo{999:...}`。package-private 便于单测。 */
    static Set<Integer> parseUsers(String out) {
        Set<Integer> set = new LinkedHashSet<Integer>();
        if (out == null) return set;
        Matcher m = USER_LINE.matcher(out);
        while (m.find()) {
            try {
                int u = Integer.parseInt(m.group(1));
                if (u >= 0) set.add(u);
            } catch (Throwable ignored) {
            }
        }
        return set;
    }

    /**
     * uid+pid -> 唯一包名；无法唯一确定时返回 null（调用方必须按 UNKNOWN 处理，不能猜）。
     * 单包 UID 直接命中，不跑 ps；共享 UID 才做进程名收敛。
     */
    static String pkgFor(int uid, int pid) {
        if (uid <= 0) return null;
        ensureUidMap(false);
        int user = uid / 100000;
        Set<String> pkgs;
        synchronized (L) {
            if (user != 0 && deniedUsers.contains(user)) return null;
            pkgs = uidPkgs.get(uid);
        }
        if (pkgs == null || pkgs.isEmpty()) {
            boolean retry;
            synchronized (L) {
                retry = System.currentTimeMillis() >= uidRetryAt;
            }
            if (retry) ensureUidMap(true);
            synchronized (L) {
                pkgs = uidPkgs.get(uid);
            }
            if (pkgs == null || pkgs.isEmpty()) return null;
        }
        if (pkgs.size() == 1) return pkgs.iterator().next();
        if (pid <= 0) return null;
        String hit = matchPkg(pkgs, psName(pid));
        if (hit == null) hit = matchPkg(pkgs, procName(pid));
        return hit;
    }

    static boolean uidUnique(int uid) {
        ensureUidMap(false);
        synchronized (L) {
            Set<String> s = uidPkgs.get(uid);
            return s != null && s.size() == 1;
        }
    }

    static int uidForPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return -1;
        ensureUidMap(false);
        synchronized (L) {
            Set<Integer> s = pkgUids.get(pkg);
            return s != null && s.size() == 1 ? s.iterator().next() : -1;
        }
    }

    private static String psName(int pid) {
        if (pid <= 0) return null;
        ensurePs();
        synchronized (L) {
            return psNames.get(pid);
        }
    }

    private static void ensurePs() {
        long now = System.currentTimeMillis();
        synchronized (L) {
            if (psBuilding) return;
            if (psLoaded && now - psAt < PS_TTL_MS) return;
            psBuilding = true;
        }
        try {
            Map<Integer, String> m = parsePs(execRaw("ps", "-A", "-o", "PID,NAME"), true);
            if (m.isEmpty()) m = parsePs(execRaw("ps", "-A"), false);
            synchronized (L) {
                if (!m.isEmpty()) {
                    psNames = m;
                    psDetail = "ok(" + m.size() + ")";
                    psLoaded = true;
                } else {
                    psDetail = "failed";
                    psLoaded = false;
                }
                psAt = System.currentTimeMillis();
            }
        } finally {
            synchronized (L) {
                psBuilding = false;
            }
        }
    }

    /** parsePs 同时兼容 `ps -A -o PID,NAME` 与 `ps -A` 两种列布局。 */
    static Map<Integer, String> parsePs(String out, boolean pidName) {
        Map<Integer, String> map = new LinkedHashMap<Integer, String>();
        if (out == null) return map;
        String[] lines = out.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String[] t = line.trim().split("\\s+");
            if (t.length < 2) continue;
            try {
                int pid;
                String name;
                if (pidName) {
                    pid = Integer.parseInt(t[0]);
                    name = t[1];
                } else {
                    if (t.length < 3) continue;
                    pid = Integer.parseInt(t[1]);
                    name = t[t.length - 1];
                }
                if (pid <= 0 || name == null || name.isEmpty()) continue;
                if ("PID".equals(name) || "NAME".equals(name)) continue;
                map.put(pid, name);
            } catch (Throwable ignored) {
            }
        }
        return map;
    }

    private static String procName(int pid) {
        if (pid <= 0) return null;
        long now = System.currentTimeMillis();
        synchronized (L) {
            String cached = procNames.get(pid);
            if (cached != null) return cached;
            Long miss = procMissAt.get(pid);
            if (miss != null && now - miss < 60000L) return null;
            if (procTries >= MAX_PROC_LOOKUPS) return null;
            procTries++;
        }
        String out = execRaw("cat", "/proc/" + pid + "/cmdline");
        String name = cleanProc(out);
        synchronized (L) {
            if (name != null) {
                procNames.put(pid, name);
                procMissAt.remove(pid);
            } else {
                procMissAt.put(pid, System.currentTimeMillis());
            }
        }
        return name;
    }

    /**
     * 把 ps/proc 的进程名收敛到 UID 名下的某个包：
     *  - 精确相等优先；
     *  - ps 的 NAME 会被截到 15 字符，允许“包名前缀”唯一命中；
     *  - 进程名可能是 `包名:服务名`，调用前已截断到冒号前；
     *  - 多个候选一律返回 null（不猜）。
     */
    static String matchPkg(Set<String> pkgs, String rawName) {
        String name = cleanProc(rawName);
        if (name == null || name.length() < 4 || name.indexOf('.') < 0) return null;
        if (pkgs.contains(name)) return name;

        String prefixHit = null;
        int prefixCount = 0;
        if (name.length() >= 10) {
            for (String p : pkgs) {
                if (p != null && p.length() > name.length() && p.startsWith(name)) {
                    prefixHit = p;
                    prefixCount++;
                    if (prefixCount > 1) break;
                }
            }
        }
        if (prefixCount == 1) return prefixHit;

        String best = null;
        int bestLen = -1;
        int ties = 0;
        for (String p : pkgs) {
            if (p == null || p.isEmpty()) continue;
            if (name.length() > p.length() + 1 && name.startsWith(p + ".")) {
                if (p.length() > bestLen) {
                    best = p;
                    bestLen = p.length();
                    ties = 1;
                } else if (p.length() == bestLen) {
                    ties++;
                }
            }
        }
        return best != null && ties == 1 ? best : null;
    }

    private static String cleanProc(String raw) {
        if (raw == null) return null;
        String s = raw;
        int z = s.indexOf('\u0000');
        if (z >= 0) s = s.substring(0, z);
        s = s.trim();
        int ws = -1;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                ws = i;
                break;
            }
        }
        if (ws > 0) s = s.substring(0, ws);
        if (s.startsWith("{")) {
            int e = s.indexOf('}');
            if (e > 0) s = s.substring(1, e);
        }
        int colon = s.indexOf(':');
        if (colon > 0) s = s.substring(0, colon);
        if (s.endsWith("...")) s = s.substring(0, s.length() - 3);
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    private static String execRaw(String... cmd) {
        try {
            String[] r = Shz.exec(cmd);
            if (r == null || r.length < 2 || r[1] == null) return null;
            if ("-1".equals(r[0])) return null;
            String out = r[1];
            if (out.length() >= SHELL_CAP - 64) return null;
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String joinInts(Set<Integer> set) {
        StringBuilder sb = new StringBuilder();
        for (Integer i : set) {
            if (sb.length() > 0) sb.append(',');
            sb.append(i);
        }
        return sb.toString();
    }
}
