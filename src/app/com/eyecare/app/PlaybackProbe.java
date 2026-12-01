package com.eyecare.app;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用 shell 的 audio_flinger 视图判断「目标是否真的在混音」。
 *
 * dumpsys audio 的 state:started 只是播放器状态，抖音/番茄暂停后常留下
 * started 但 inactive、音量 -inf 的残轨，不能据此判定成功或失败。
 *
 * 解析要点（跨 OEM）：
 *  - 只解析 "N Tracks of which M are active" 之后的当前 track 表；
 *    audio_flinger 里还有大量带时间戳的历史行（AT::add ...），必须排除；
 *  - 数字列按 token 形状和表头 token 序列定位，不能按字符列：
 *    实测表头和数据行会差 1 个字符（-1e-06 等），按字符偏移必然错位；
 *  - 音量取 G/L/R/VS/PortVol 五个 token；G=-inf、PortVol=-inf 或 L/R 双 -inf
 *    都表示这条轨道实际静音；
 *  - 表头/数据形状对不上、行数少于声明、输出被 4MB 截断时，一律 UNKNOWN，
 *    绝不把「解析不出来」当成「已静音」。
 */
final class PlaybackProbe {
    enum State { AUDIBLE, MUTED, SILENT, STOPPED, UNKNOWN }

    static final class Info {
        final State state;
        final int started;
        final int active;
        final int audible;
        final String detail;

        Info(State state, int started, int active, int audible, String detail) {
            this.state = state;
            this.started = started;
            this.active = active;
            this.audible = audible;
            this.detail = detail;
        }

        boolean isAudible() {
            return state == State.AUDIBLE;
        }

        /**
         * 是否正在播放：AUDIBLE 或「有轨道在走但音量为 -inf」的 MUTED。
         * 护眼休息的目标是保留播放进度，静音看视频同样算播放。
         */
        boolean isPlaying() {
            return state == State.AUDIBLE || state == State.MUTED;
        }
    }

    /** 当前 track 行：可选 Type + 数字 Id + yes/no + pid/uid + 其余列。 */
    private static final Pattern TRACK_ROW = Pattern.compile(
            "^\\s*(?:([A-Za-z][A-Za-z0-9_]*)\\s+)?(\\d+)\\s+(yes|no)\\s+"
                    + "(\\d+)\\s*/\\s*(\\d+)\\s+(.*)$");

    private static final Pattern TRACKS_LINE = Pattern.compile(
            "(\\d+)\\s+Tracks of which\\s+(\\d+)\\s+are active");

    /**
     * Fast tracks 段没有 G/L/PortVol 列，不能判断音量；但若其中出现 Active=yes 的
     * pid，说明这条轨道可能仍在混音。只登记 pid，不把它当 audible（无法判断就 UNKNOWN）。
     */
    private static final Pattern FAST_ROW = Pattern.compile(
            "(\\d+)\\s+(yes|no)\\s+(\\d+)\\s*/\\s*(\\d+)\\b");

    private static final int SHELL_CAP = 4 * 1024 * 1024;
    private static final String[] EMPTY = new String[0];

    private PlaybackProbe() {
    }

    static Map<String, Info> snapshot(android.content.Context c, ShellAudio.Snapshot snap) {
        Map<String, Info> out = new LinkedHashMap<String, Info>();
        if (snap == null || !snap.ok || snap.states.isEmpty()) return out;
        Flinger fl = readFlinger();
        for (Map.Entry<String, Map<String, String>> e : snap.states.entrySet()) {
            out.put(e.getKey(), probeWith(e.getKey(), snap, fl));
        }
        return out;
    }

    static Info probe(android.content.Context c, String pkg, ShellAudio.Snapshot snap) {
        if (snap == null || !snap.ok) {
            return new Info(State.UNKNOWN, 0, 0, 0, "audio snapshot unavailable");
        }
        return probeWith(pkg, snap, readFlinger());
    }

    /** 恢复观测：一次读取后的 flinger 可供多个包共享，避免每个包都跑一次 dumpsys。 */
    static Flinger flingerRead() {
        return readFlinger();
    }

    /** 用调用方共享的 snapshot/flinger 计算单个包的状态；不改动既有 probe 语义。 */
    static Info probeWithFlinger(String pkg, ShellAudio.Snapshot snap, Flinger fl) {
        if (snap == null || !snap.ok) {
            return new Info(State.UNKNOWN, 0, 0, 0, "audio snapshot unavailable");
        }
        if (fl == null) {
            return probeWith(pkg, snap, readFlinger());
        }
        return probeWith(pkg, snap, fl);
    }

    private static Info probeWith(String pkg, ShellAudio.Snapshot snap, Flinger fl) {
        int started = startedCount(snap.statesOf(pkg));
        int uid = snap.uidOf(pkg);
        Set<Integer> pids = snap.pidsOf(pkg);
        if (!fl.ok) {
            if (started == 0) return new Info(State.STOPPED, 0, 0, 0, "no track");
            return new Info(State.UNKNOWN, started, 0, 0, "flinger " + fl.detail);
        }
        if (uid <= 0) {
            return started == 0
                    ? new Info(State.STOPPED, 0, 0, 0, "no track")
                    : new Info(State.UNKNOWN, started, 0, 0, "uid unresolved");
        }

        boolean fastRisk = false;
        if (pids != null) {
            for (Integer pid : pids) {
                if (pid != null && fl.fastActivePids.contains(key(uid, pid))) {
                    fastRisk = true;
                    break;
                }
            }
        }
        Agg a = new Agg();
        boolean matched = false;
        if (pids != null) {
            for (Integer pid : pids) {
                if (pid == null || pid <= 0) continue;
                Agg t = fl.byPid.get(key(uid, pid));
                if (t != null) {
                    a.add(t);
                    matched = true;
                }
            }
        }
        // 单包 UID 且当前没有 started 轨道时，可按 UID 兜底（此时不存在共享 UID 歧义）。
        if (!matched && started == 0 && DeviceCapabilities.uidUnique(uid)) {
            Agg t = fl.byUid.get(uid);
            if (t != null) {
                a.add(t);
                matched = true;
            }
        }
        if (fastRisk && a.audible == 0) {
            // Fast tracks 无音量列：可能仍在响，也可能已静音。不猜，交给上层跳过。
            return new Info(State.UNKNOWN, started, a.active, 0,
                    "fast track, volume unavailable");
        }
        if (!matched) {
            if (started == 0) return new Info(State.STOPPED, 0, 0, 0, "no track");
            if (fl.partial) {
                return new Info(State.UNKNOWN, started, 0, 0,
                        "flinger rows " + fl.parsed + "/" + fl.declared);
            }
            return new Info(State.SILENT, started, 0, 0, "started residual, no active track");
        }
        if (a.audible > 0) {
            return new Info(State.AUDIBLE, started, a.active, a.audible,
                    "started=" + started + " active=" + a.active + " audible=" + a.audible);
        }
        if (a.unknownActive > 0) {
            return new Info(State.UNKNOWN, started, a.active, 0,
                    "active volume unparsed");
        }
        if (a.active > 0) {
            // 480：轨道在走但音量为 -inf。若其中有 USAGE_MEDIA 的 started 轨，
            // 说明用户在看/在播媒体（系统音量 0、App 内静音、蓝牙断开都常见），
            // 只静音不等于没播放，休息时同样要暂停并恢复；游戏/提示音等非媒体
            // usage 不纳入，保持“直播/游戏不碰”的边界。
            if (snap.mediaStartedOf(pkg) > 0) {
                return new Info(State.MUTED, started, a.active, 0,
                        "playing muted (volume -inf)");
            }
            return new Info(State.SILENT, started, a.active, 0,
                    "active but muted (non-media usage)");
        }
        if (started > 0) {
            return new Info(State.SILENT, started, 0, 0, "started residual, active=0");
        }
        return new Info(State.STOPPED, 0, 0, 0, "no started");
    }

    private static int startedCount(Map<String, String> stateMap) {
        int n = 0;
        if (stateMap != null) {
            for (String s : stateMap.values()) {
                if ("started".equals(s)) n++;
            }
        }
        return n;
    }

    private static Flinger readFlinger() {
        Flinger f = new Flinger();
        String[] r;
        try {
            r = Shz.exec("dumpsys", "media.audio_flinger");
        } catch (Throwable t) {
            f.detail = "exec: " + t;
            return f;
        }
        if (r == null || r.length < 2) {
            f.detail = "no output";
            return f;
        }
        if ("-1".equals(r[0])) {
            f.detail = "timeout/denied";
            return f;
        }
        String out = r[1];
        if (out == null || out.length() < 80) {
            f.detail = "empty output";
            return f;
        }
        if (out.length() >= SHELL_CAP - 64) {
            f.detail = "truncated at 4MB";
            return f;
        }
        return parseFlinger(out);
    }

    /**
     * 媒体暂停能力检测用：读一次 audio_flinger，只回答“能否解析”，
     * 不改变 {@link #snapshot} / {@link #probe} 的既有判定语义。
     */
    static FlCap flingerCapability() {
        Flinger f = readFlinger();
        if (f == null) return new FlCap(false, "null");
        // 设备空闲、没有注册音频轨时，部分 ROM（vivo）不打印 Track 表；
        // 只要 dump 里有 Output thread 结构，说明内容读到了，不能判“不可解析”。
        if (!f.ok && f.tables == 0 && f.threads > 0) {
            return new FlCap(true, "idle (no track table)");
        }
        return new FlCap(f.ok, f.detail);
    }

    static final class FlCap {
        final boolean ok;
        final String detail;

        FlCap(boolean ok, String detail) {
            this.ok = ok;
            this.detail = detail;
        }
    }

    /** 纯解析，package-private 便于本地单测；不发起任何 shell 调用。 */
    static Flinger parseFlinger(String out) {
        Flinger f = new Flinger();
        if (out == null) {
            f.detail = "null";
            return f;
        }
        Header hdr = null;
        boolean inTracks = false;
        boolean inFast = false;
        String[] lines = out.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.indexOf("Fast tracks") >= 0) {
                inTracks = false;
                inFast = true;
                hdr = null;
                continue;
            }
            if (line.startsWith("Output thread") || line.startsWith("Output Thread")) {
                f.threads++;
                inTracks = false;
                inFast = false;
                hdr = null;
                continue;
            }
            if (!inTracks) {
                Matcher tm = TRACKS_LINE.matcher(line);
                if (!inFast && tm.find()) {
                    f.tables++;
                    f.declared += intOf(tm.group(1), 0);
                    inTracks = true;
                    hdr = null;
                    continue;
                }
                if (inFast) {
                    Matcher fm = FAST_ROW.matcher(line);
                    if (fm.find() && "yes".equals(fm.group(2))) {
                        int fuid = intOf(fm.group(4), -1);
                        int fpid = intOf(fm.group(3), -1);
                        if (fuid > 0 && fpid > 0) f.fastActivePids.add(key(fuid, fpid));
                    }
                }
                continue;
            }
            if (line.indexOf("Client(pid/uid)") >= 0) {
                hdr = parseHeader(line);
                continue;
            }
            if (isSectionEnd(line)) {
                inTracks = false;
                hdr = null;
                continue;
            }
            Matcher m = TRACK_ROW.matcher(line);
            if (!m.matches()) continue;
            int pid = intOf(m.group(4), -1);
            int uid = intOf(m.group(5), -1);
            if (pid <= 0 || uid <= 0) {
                f.malformed++;
                continue;
            }
            String rest = m.group(6);
            String[] t = rest == null || rest.trim().isEmpty()
                    ? EMPTY : rest.trim().split("\\s+");
            Double[] v = null;
            if (hdr != null && hdr.valid()) {
                v = volumes(t, hdr);
            }
            if (v == null) {
                v = classicVolumes(t);
            }
            if (v == null) f.unparsed++;
            boolean active = "yes".equals(m.group(3));
            Row row = new Row(active, v != null, v != null && isMuted(v));
            f.parsed++;
            Long key = key(uid, pid);
            Agg byPid = f.byPid.get(key);
            if (byPid == null) {
                byPid = new Agg();
                f.byPid.put(key, byPid);
            }
            row.addTo(byPid);
            Agg byUid = f.byUid.get(uid);
            if (byUid == null) {
                byUid = new Agg();
                f.byUid.put(uid, byUid);
            }
            row.addTo(byUid);
        }
        f.partial = f.declared > 0 && f.parsed < f.declared;
        if (f.tables == 0) {
            f.detail = "no track table";
            return f;
        }
        if (f.declared > 0 && f.parsed == 0) {
            f.detail = "rows unparsed";
            return f;
        }
        f.ok = true;
        f.detail = "tables=" + f.tables + " declared=" + f.declared
                + " parsed=" + f.parsed + " unparsed=" + f.unparsed
                + (f.partial ? " partial" : "");
        return f;
    }

    private static boolean isSectionEnd(String line) {
        if (line.startsWith("Output thread") || line.startsWith("Output Thread")) return true;
        if (line.indexOf("Fast tracks") >= 0) return true;
        if (line.startsWith("In buffer")) return true;
        if (line.startsWith("Active tracks") && line.indexOf("Client(pid/uid)") < 0) return true;
        return false;
    }

    private static Double[] volumes(String[] t, Header h) {
        if (!shapeOk(t, h)) return null;
        if (h.pm >= 0 && h.pm < t.length && !isBool(t[h.pm])) return null;
        return volsAt(t, h.g);
    }

    private static Double[] volsAt(String[] t, int g) {
        if (g < 0 || g + 4 >= t.length) return null;
        Double[] v = new Double[5];
        for (int k = 0; k < 5; k++) {
            v[k] = vol(t[g + k]);
            if (v[k] == null) return null;
        }
        return v;
    }

    /**
     * 没有可用表头时的经典布局。按两种已知变体做形状校验：
     *  A 合并列：Session,PortId,S,Flags,Format,ChnMask,SRate,...,PortMuted=15
     *  B Chn/mask 分列：Session,PortId,S,Flags,Format,Chn,Mask,SRate,...,PortMuted=16
     * 校验 S/Flags/Format/采样率/PortMuted 形状后再取音量；对不上返回 null（UNKNOWN）。
     */
    private static Double[] classicVolumes(String[] t) {
        if (t.length < 17) return null;
        if (!isSingleLetter(t[2]) || !isHex(t[3]) || !isHex(t[4])) return null;
        if (t.length > 7 && isHex(t[5]) && isHex(t[6]) && isRate(t[7])) {
            Double[] v = volsAt(t, 11);
            if (v != null && isBool(t[16])) return v;
        }
        if (isHex(t[5]) && isRate(t[6])) {
            for (int bo = 15; bo <= 16 && bo < t.length; bo++) {
                if (!isBool(t[bo])) continue;
                Double[] v = volsAt(t, bo - 5);
                if (v != null) return v;
            }
        }
        return null;
    }

    private static boolean shapeOk(String[] t, Header h) {
        return h.s >= 0 && h.s < t.length && isSingleLetter(t[h.s])
                && h.flags >= 0 && h.flags < t.length && t[h.flags] != null && isHex(t[h.flags])
                && h.format >= 0 && h.format < t.length && t[h.format] != null && isHex(t[h.format])
                && h.chn >= 0 && h.chn < t.length && t[h.chn] != null && isHex(t[h.chn])
                && h.srate >= 0 && h.srate < t.length && isRate(t[h.srate]);
    }

    private static Header parseHeader(String line) {
        String[] t = line.trim().split("\\s+");
        int c = -1;
        for (int i = 0; i < t.length; i++) {
            if (t[i].startsWith("Client")) {
                c = i;
                break;
            }
        }
        if (c < 0) return null;
        Header h = new Header();
        int d = 0;
        int i = c + 1;
        while (i < t.length) {
            String n = t[i];
            String n1 = i + 1 < t.length ? t[i + 1] : "";
            if ("Port".equals(n) && "Id".equals(n1)) {
                i += 2;
                d++;
                continue;
            }
            if ("Chn".equals(n) && "mask".equals(n1)) {
                h.chn = d++;
                i += 2;
                continue;
            }
            if ("PortId".equals(n)) {
                i++;
                d++;
                continue;
            }
            if ("ChnMask".equals(n)) {
                h.chn = d++;
                i++;
                continue;
            }
            if ("Session".equals(n)) {
                d++;
                i++;
                continue;
            }
            if ("S".equals(n)) {
                h.s = d++;
                i++;
                continue;
            }
            if ("Flags".equals(n)) {
                h.flags = d++;
                i++;
                continue;
            }
            if ("Format".equals(n)) {
                h.format = d++;
                i++;
                continue;
            }
            if ("SRate".equals(n)) {
                h.srate = d++;
                i++;
                continue;
            }
            if ("ST".equals(n) || "Usg".equals(n) || "CT".equals(n)) {
                d++;
                i++;
                continue;
            }
            if ("G".equals(n) && isDb(n1)) {
                h.g = d++;
                i += 2;
                continue;
            }
            if ("L".equals(n) && isDb(n1)) {
                h.l = d++;
                i += 2;
                continue;
            }
            if ("R".equals(n) && isDb(n1)) {
                h.r = d++;
                i += 2;
                continue;
            }
            if ("VS".equals(n) && isDb(n1)) {
                h.vs = d++;
                i += 2;
                continue;
            }
            if ("PortVol".equals(n)) {
                h.pv = d++;
                i += isDb(n1) ? 2 : 1;
                continue;
            }
            if ("PortMuted".equals(n)) {
                h.pm = d++;
                i++;
                continue;
            }
            if (isTailField(n)) {
                d++;
                i++;
                continue;
            }
            i++;
        }
        return h.valid() ? h : null;
    }

    private static boolean isTailField(String n) {
        return "Server".equals(n) || "FrmCnt".equals(n) || "FrmRdy".equals(n)
                || "F".equals(n) || "Underruns".equals(n) || "Flushed".equals(n)
                || "BitPerfect".equals(n) || "InternalMute".equals(n)
                || "Latency".equals(n);
    }

    private static boolean isDb(String s) {
        return "db".equalsIgnoreCase(s) || "dB".equals(s);
    }

    private static boolean isBool(String s) {
        return "true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s);
    }

    private static boolean isSingleLetter(String s) {
        return s != null && s.length() == 1 && Character.isLetter(s.charAt(0));
    }

    private static boolean isHex(String s) {
        if (s == null || s.isEmpty() || s.length() > 18) return false;
        int from = 0;
        if (s.length() > 2 && s.charAt(0) == '0' && (s.charAt(1) == 'x' || s.charAt(1) == 'X')) {
            from = 2;
            if (from >= s.length()) return false;
        }
        for (int i = from; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean hex = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
            if (!hex) return false;
        }
        return true;
    }

    private static boolean isRate(String s) {
        if (s == null || s.isEmpty()) return false;
        try {
            double d = Double.parseDouble(s);
            return !Double.isNaN(d) && d >= 1000d && d <= 1000000d;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Double vol(String s) {
        if (s == null) return null;
        String v = s.trim();
        if (v.isEmpty() || v.indexOf(',') >= 0) return null;
        if ("-inf".equalsIgnoreCase(v) || "-infinity".equalsIgnoreCase(v)) {
            return Double.NEGATIVE_INFINITY;
        }
        if ("inf".equalsIgnoreCase(v) || "infinity".equalsIgnoreCase(v)) {
            return Double.POSITIVE_INFINITY;
        }
        try {
            double d = Double.parseDouble(v);
            return Double.isNaN(d) ? null : Double.valueOf(d);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isNegInf(Double d) {
        return d != null && d.doubleValue() == Double.NEGATIVE_INFINITY;
    }

    private static boolean isMuted(Double[] v) {
        if (v == null || v.length < 5) return false;
        if (isNegInf(v[0])) return true;          // G db
        if (isNegInf(v[4])) return true;          // PortVol dB
        return isNegInf(v[1]) && isNegInf(v[2]);  // L/R 双 -inf
    }

    private static Long key(int uid, int pid) {
        return Long.valueOf((((long) uid) << 32) | (pid & 0xffffffffL));
    }

    private static int intOf(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /** 解析结果：ok=false 表示这轮 flinger 不能用于判断，调用方必须 UNKNOWN/不动作。 */
    static final class Flinger {
        boolean ok;
        boolean partial;
        int tables;
        int threads;
        int declared;
        int parsed;
        int unparsed;
        int malformed;
        String detail = "";
        final Map<Long, Agg> byPid = new LinkedHashMap<Long, Agg>();
        final Map<Integer, Agg> byUid = new LinkedHashMap<Integer, Agg>();
        final Set<Long> fastActivePids = new LinkedHashSet<Long>();
    }

    static final class Agg {
        int tracks;
        int active;
        int audible;
        int unknownActive;

        void add(Agg o) {
            if (o == null) return;
            tracks += o.tracks;
            active += o.active;
            audible += o.audible;
            unknownActive += o.unknownActive;
        }
    }

    private static final class Row {
        final boolean active;
        final boolean volumeParsed;
        final boolean muted;

        Row(boolean active, boolean volumeParsed, boolean muted) {
            this.active = active;
            this.volumeParsed = volumeParsed;
            this.muted = muted;
        }

        void addTo(Agg a) {
            a.tracks++;
            if (!active) return;
            a.active++;
            if (!volumeParsed) {
                // 解析不出音量时不能当作「在响」：否则会退化成旧的 -inf 误判。
                a.unknownActive++;
                return;
            }
            if (muted) return;
            a.audible++;
        }
    }

    /** 表头 token -> 数据 token 下标；处理 Port Id / Chn mask / G db 等复合表头。 */
    private static final class Header {
        int s = -1;
        int flags = -1;
        int format = -1;
        int chn = -1;
        int srate = -1;
        int g = -1;
        int l = -1;
        int r = -1;
        int vs = -1;
        int pv = -1;
        int pm = -1;

        boolean valid() {
            return s >= 0 && flags >= 0 && format >= 0 && chn >= 0
                    && srate >= 0 && g >= 0 && l >= 0 && r >= 0 && pv >= 0;
        }
    }
}
