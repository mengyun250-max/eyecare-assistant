package com.eyecare.app.usage;

import android.app.AppOpsManager;
import android.app.KeyguardManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 本地用眼数据引擎。
 *
 * <p>数据来源有两块：
 * <ul>
 *   <li>系统的使用情况事件（UsageEvents）：前台应用切换、亮灭屏、锁屏/解锁；</li>
 *   <li>应用自己的休息历史数据库 history.db：只读统计今天的休息次数与完成率。</li>
 * </ul>
 *
 * <p>所有对外方法都不会抛异常：没有权限、没有数据、数据库还没创建时，
 * 返回空对象或 0，界面可以直接渲染空态。
 *
 * <p>计算全部按本地时区的日界线（当天 0 点）做跨天截断；
 * 最近一次查询结果按 30 秒静态缓存，避免界面反复刷新时扫描大量事件。
 * 事件查询与聚合是 O(事件数) 的，建议在后台线程调用 today/lastDays/breaksToday。
 */
public final class UsageEngine {

    private UsageEngine() {
    }

    // ------------------------------------------------------------------
    // 对外数据结构
    // ------------------------------------------------------------------

    /** 单个应用在某一天的前台使用情况。 */
    public static final class AppUse {
        public final String pkg;
        public final String label;
        public final long ms;
        public final int sessions;

        public AppUse(String pkg, String label, long ms, int sessions) {
            this.pkg = pkg;
            this.label = label;
            this.ms = ms;
            this.sessions = sessions;
        }
    }

    /** 某一天的用眼汇总；apps 已按使用时长降序排列。 */
    public static final class DayUse {
        /** 当天本地 0 点的时间戳（毫秒）。 */
        public final long dayStart;
        /** 亮屏累计时长（毫秒），按日界线截断。 */
        public final long screenOnMs;
        /** 解锁次数。 */
        public final long unlockCount;
        /** 各应用前台会话时长之和（毫秒）。 */
        public final long totalForegroundMs;
        /** 当天最长的一次前台会话（毫秒）。 */
        public final long longestSessionMs;
        /** 从最近一个连续使用段起点到现在的时长（毫秒）；只有今天有效。 */
        public final long continuousMs;
        /**
         * 当天最长的一次连续用眼段（毫秒）：屏幕亮着且未锁屏，切换应用不清零；
         * 只有息屏或锁屏才断开。与 {@link #continuousMs} 同口径。
         */
        public final long longestContinuousMs;
        /** 当天用过的应用，按时长降序。 */
        public final List<AppUse> apps;
        /** 0-23 点各小时的前台使用时长（毫秒），用于 24 小时图表。 */
        public final long[] hourlyMs;

        public DayUse(long dayStart, long screenOnMs, long unlockCount,
                      long totalForegroundMs, long longestSessionMs,
                      long continuousMs, long longestContinuousMs,
                      List<AppUse> apps, long[] hourlyMs) {
            this.dayStart = dayStart;
            this.screenOnMs = screenOnMs;
            this.unlockCount = unlockCount;
            this.totalForegroundMs = totalForegroundMs;
            this.longestSessionMs = longestSessionMs;
            this.continuousMs = continuousMs;
            this.longestContinuousMs = longestContinuousMs;
            this.apps = apps == null ? Collections.<AppUse>emptyList() : apps;
            this.hourlyMs = hourlyMs == null ? new long[24] : hourlyMs;
        }
    }

    /** 今天的休息统计。 */
    public static final class BreakStats {
        /** 今天的休息记录总数（含跳过、失败）。 */
        public final int total;
        /** status=ok 的记录数。 */
        public final int completed;
        /** earlyExit=1 的记录数（提前结束）。 */
        public final int early;
        /** status=skipped 的记录数。 */
        public final int skipped;
        /** 今天所有记录 breakSec 之和（秒）。 */
        public final long breakSec;
        /** 达标率百分比：(completed - early) / (total - skipped)，四舍五入。 */
        public final int ratePercent;

        public BreakStats(int total, int completed, int early, int skipped,
                          long breakSec, int ratePercent) {
            this.total = total;
            this.completed = completed;
            this.early = early;
            this.skipped = skipped;
            this.breakSec = breakSec;
            this.ratePercent = ratePercent;
        }
    }

    /** 某一天某个小时内的前台应用明细，供面板长按查看。 */
    public static final class HourUse {
        /** 小时（0..23）。 */
        public final int hour;
        /** 该小时前台应用总时长（毫秒），上限 3600000。 */
        public final long totalMs;
        /** 该小时内解锁/亮屏开始次数；无法判断时给 0。 */
        public final int unlockCount;
        /** 该小时用过的应用，按时长降序。 */
        public final List<AppUse> apps;

        public HourUse(int hour, long totalMs, int unlockCount, List<AppUse> apps) {
            this.hour = hour;
            this.totalMs = totalMs;
            this.unlockCount = unlockCount;
            this.apps = apps == null ? Collections.<AppUse>emptyList() : apps;
        }
    }

    // ------------------------------------------------------------------
    // 参数
    // ------------------------------------------------------------------

    /** 同一天结果的缓存时长。 */
    private static final long CACHE_MS = 30000L;
    /** 事件查询向前多看 12 小时，用于还原日界线时刻已经在进行中的会话。 */
    private static final long PRE_ROLL_MS = 12L * 60L * 60L * 1000L;
    /** 同一页面被短暂打断（如系统弹窗）后这么快恢复，不拆分会话。 */
    private static final long SAME_PKG_MERGE_MS = 3000L;
    /** 单次最多查 28 天。 */
    public static final int MAX_DAYS = 28;

    private static final Object LOCK = new Object();
    private static final HashMap<String, String> LABEL_CACHE = new HashMap<>();

    private static DayUse sToday;
    private static long sTodayDay;
    private static long sTodayAt;
    private static long sTodaySegStart = -1L;

    private static List<DayUse> sDays;
    private static int sDaysN;
    private static long sDaysDay;
    private static long sDaysAt;

    private static BreakStats sBreaks;
    private static long sBreaksDay;
    private static long sBreaksAt;

    private static HourUse sHour;
    private static long sHourDay;
    private static int sHourH;
    private static long sHourAt;

    private static final String ARCHIVE_PREFS = "usage_archive";
    private static final String PREF_ARCHIVE_START = "start_day";
    private static final String PREF_ARCHIVE_SYNC = "last_sync_at";
    private static final long ARCHIVE_INTERVAL_MS = 5L * 60L * 1000L;
    private static final Object ARCHIVE_LOCK = new Object();
    private static boolean sArchiveRunning;
    private static long sArchiveTryAt;
    private static final ExecutorService ARCHIVE_IO = Executors.newSingleThreadExecutor(
            new ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "eyecare-usage-archive");
                    t.setDaemon(true);
                    return t;
                }
            });

    // ------------------------------------------------------------------
    // 对外 API
    // ------------------------------------------------------------------

    /**
     * 是否已获得「使用情况访问」权限。
     * 用 AppOps 判断，和系统设置里的开关一致；任何异常都按无权限处理。
     */
    public static boolean available(Context c) {
        if (c == null) return false;
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            int mode = Build.VERSION.SDK_INT >= 29
                    ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                            Process.myUid(), c.getPackageName())
                    : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                            Process.myUid(), c.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 触发一次后台归档（节流：5 分钟内最多真正查一次）。只在护眼总开关开启、
     * 已获得使用情况权限时写入；调用方可以在主线程或服务循环里放心调用。
     */
    public static void syncArchiveAsync(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext();
        final Context ctx = app != null ? app : c;
        if (!usageArchiveEnabled(ctx)) return;
        final long now = System.currentTimeMillis();
        synchronized (ARCHIVE_LOCK) {
            if (sArchiveRunning) return;
            if (sArchiveTryAt > 0L && now >= sArchiveTryAt
                    && now - sArchiveTryAt < ARCHIVE_INTERVAL_MS) {
                return;
            }
            sArchiveRunning = true;
            sArchiveTryAt = now;
        }
        try {
            ARCHIVE_IO.execute(new Runnable() {
                @Override public void run() {
                    try {
                        syncArchiveNow(ctx);
                    } catch (Throwable ignored) {
                    } finally {
                        synchronized (ARCHIVE_LOCK) {
                            sArchiveRunning = false;
                        }
                    }
                }
            });
        } catch (Throwable t) {
            synchronized (ARCHIVE_LOCK) {
                sArchiveRunning = false;
            }
        }
    }

    private static boolean usageArchiveEnabled(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences("eyecare", Context.MODE_PRIVATE);
            return sp.getBoolean("enabled", true);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void syncArchiveNow(Context c) {
        if (c == null || !usageArchiveEnabled(c) || !available(c)) return;
        long now = System.currentTimeMillis();
        long today = startOfDay(now);
        SharedPreferences sp = c.getSharedPreferences(ARCHIVE_PREFS, Context.MODE_PRIVATE);
        long lastSync = sp.getLong(PREF_ARCHIVE_SYNC, 0L);
        if (lastSync > now) lastSync = 0L;
        if (lastSync > 0L && now - lastSync < ARCHIVE_INTERVAL_MS) return;

        long startDay = sp.getLong(PREF_ARCHIVE_START, 0L);
        if (startDay <= 0L) {
            long earliest = -1L;
            try {
                earliest = earliestEventDay(c, addDays(today, -(MAX_DAYS - 1)), addDays(today, 1));
            } catch (Throwable ignored) {
            }
            startDay = earliest > 0L ? Math.min(startOfDay(earliest), today) : today;
            sp.edit().putLong(PREF_ARCHIVE_START, startDay).apply();
        }
        if (startDay > today) startDay = today;

        long minDay = addDays(today, -(MAX_DAYS - 1));
        long fromDay;
        if (lastSync <= 0L) {
            // 首次同步：把系统目前还给得到的历史一起带回本地归档。
            fromDay = Math.max(startDay, minDay);
        } else if (lastSync >= today) {
            // 今天已经同步过：只刷新今天。
            fromDay = Math.max(startDay, today);
        } else {
            // 从上次同步所在那天开始补齐；也顺带刷新昨天，避免跨天时漏掉尾部。
            long lastDay = startOfDay(lastSync);
            fromDay = Math.max(startDay, Math.min(lastDay, addDays(today, -1)));
        }
        if (fromDay < minDay) fromDay = minDay;
        if (fromDay > today) fromDay = today;

        int n = 1;
        long d = fromDay;
        while (d < today && n < MAX_DAYS) {
            d = addDays(d, 1);
            n++;
        }
        Result r;
        try {
            r = compute(c, n, today, now);
        } catch (Throwable t) {
            return;
        }
        UsageArchive.saveDays(c, r.days);
        sp.edit().putLong(PREF_ARCHIVE_SYNC, now).apply();
    }

    /**
     * 今天的用眼汇总。无权限、无数据或查询失败时返回全 0 的空对象，永不返回 null。
     */
    public static DayUse dayAt(Context c, long dayStart) {
        long today = startOfDay(System.currentTimeMillis());
        long end = dayStart >= today ? System.currentTimeMillis() : addDays(dayStart, 1);
        if (end <= dayStart) return emptyDay(dayStart);
        Result r = compute(c, 1, dayStart, end);
        return withArchive(c, r.days.get(0));
    }

    /**
     * 任意时间窗内的亮屏时长（毫秒）。用于「昨日同时段」这类对比；
     * 窗口跨到当前时刻时会自动截断到 now。
     */
    public static long screenOnBetween(Context c, long from, long to) {
        if (to <= from) return 0L;
        long end = Math.min(to, System.currentTimeMillis());
        if (end <= from) return 0L;
        try {
            Result r = compute(c, 1, from, end);
            if (r == null || r.days == null || r.days.isEmpty()) return 0L;
            DayUse d = r.days.get(0);
            return d == null ? 0L : Math.max(0L, d.screenOnMs);
        } catch (Throwable t) {
            return 0L;
        }
    }

    /**
     * 事件流里最早一条事件所在日的 0 点；[from, to) 内没有任何事件时返回 -1。
     * 用来把范围视图裁到系统明细真正还能回溯到的第一天，避免前面留一整段 0。
     */
    public static long earliestEventDay(Context c, long from, long to) {
        if (c == null || to <= from) return -1L;
        try {
            UsageStatsManager usm = (UsageStatsManager)
                    c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return -1L;
            UsageEvents ev = usm.queryEvents(from, to);
            if (ev == null) return -1L;
            UsageEvents.Event e = new UsageEvents.Event();
            if (!ev.hasNextEvent() || !ev.getNextEvent(e)) return -1L;
            long t = e.getTimeStamp();
            return t >= from ? startOfDay(t) : -1L;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /**
     * [from, to) 内有数据的最早一天（取系统事件与本地归档中更早的一个）；
     * 都没有时返回 -1。用于范围视图裁剪到真正有数据的第一天。
     */
    public static long earliestDataDay(Context c, long from, long to) {
        long first = -1L;
        try {
            first = earliestEventDay(c, from, to);
        } catch (Throwable ignored) {
        }
        long archived = -1L;
        try {
            archived = UsageArchive.earliestDay(c, from, to);
        } catch (Throwable ignored) {
        }
        if (archived > 0L && (first <= 0L || archived < first)) return archived;
        return first;
    }

    /** [fromDayStart, toDayStart) 每天是否有本地归档数据，按本地零点对齐。 */
    public static boolean[] archivedDays(Context c, long fromDayStart, long toDayStart) {
        try {
            return UsageArchive.daysInRange(c, fromDayStart, toDayStart);
        } catch (Throwable t) {
            return new boolean[0];
        }
    }

    /** 有本地归档数据的年份（升序）。 */
    public static int[] archivedYears(Context c) {
        try {
            return UsageArchive.dataYears(c);
        } catch (Throwable t) {
            return new int[0];
        }
    }

    /**
     * 今天的用眼汇总。无权限、无数据或查询失败时返回全 0 的空对象，永不返回 null。
     */
    public static DayUse today(Context c) {
        long now = System.currentTimeMillis();
        long day = startOfDay(now);
        synchronized (LOCK) {
            if (sToday != null && sTodayDay == day
                    && now >= sTodayAt && now - sTodayAt < CACHE_MS) {
                return sToday;
            }
        }
        Result r = compute(c, 1, startOfDay(now), now);
        DayUse d = r.days.get(0);
        synchronized (LOCK) {
            sToday = d;
            sTodayDay = day;
            sTodayAt = now;
            sTodaySegStart = r.segStart;
        }
        return d;
    }

    /**
     * 最近 days 天的汇总，含今天；返回顺序从早到晚，最后一个元素是今天。
     * days 超过 8 按 8 处理，小于等于 0 返回空列表。任何情况下都不返回 null。
     */
    public static List<DayUse> lastDays(Context c, int days) {
        if (days <= 0) return Collections.emptyList();
        int n = Math.min(days, MAX_DAYS);
        long now = System.currentTimeMillis();
        long day = startOfDay(now);
        synchronized (LOCK) {
            if (sDays != null && sDaysN == n && sDaysDay == day
                    && now >= sDaysAt && now - sDaysAt < CACHE_MS) {
                return sDays;
            }
        }
        Result r = compute(c, n, startOfDay(now), now);
        List<DayUse> merged = new ArrayList<DayUse>(r.days.size());
        for (int i = 0; i < r.days.size(); i++) {
            merged.add(withArchive(c, r.days.get(i)));
        }
        List<DayUse> out = Collections.unmodifiableList(merged);
        synchronized (LOCK) {
            sDays = out;
            sDaysN = n;
            sDaysDay = day;
            sDaysAt = now;
            sToday = out.get(n - 1);
            sTodayDay = day;
            sTodayAt = now;
            sTodaySegStart = r.segStart;
        }
        return out;
    }

    /**
     * 以 endDayStart 为最后一天的最近 days 天汇总；endDayStart 可为今天或过去的某天。
     */
    public static List<DayUse> daysEnding(Context c, long endDayStart, int days) {
        if (days <= 0) return Collections.emptyList();
        long now = System.currentTimeMillis();
        long today = startOfDay(now);
        if (endDayStart >= today) {
            int n = Math.min(days, MAX_DAYS);
            if (n == days) return lastDays(c, n);
        }
        int n = Math.min(days, MAX_DAYS);
        long end = Math.min(addDays(endDayStart, 1), now);
        if (end <= endDayStart) return Collections.emptyList();
        Result r = compute(c, n, endDayStart, end);
        List<DayUse> merged = new ArrayList<DayUse>(r.days.size());
        for (int i = 0; i < r.days.size(); i++) {
            merged.add(withArchive(c, r.days.get(i)));
        }
        return Collections.unmodifiableList(merged);
    }

    /**
     * 当前连续用眼时长。屏幕灭或锁屏时返回 0。
     * 与 today() 共用 30 秒缓存；缓存内的起点直接用当前时间计算，读数会持续增长。
     */
    public static long continuousUseMs(Context c) {
        try {
            long now = System.currentTimeMillis();
            if (c != null) {
                PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                if (pm == null || !pm.isInteractive()) return 0L;
                KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null && km.isKeyguardLocked()) return 0L;
            }
            long day = startOfDay(now);
            long seg;
            synchronized (LOCK) {
                if (sToday != null && sTodayDay == day
                        && now >= sTodayAt && now - sTodayAt < CACHE_MS) {
                    seg = sTodaySegStart;
                } else {
                    Result r = compute(c, 1, startOfDay(now), now);
                    sToday = r.days.get(0);
                    sTodayDay = day;
                    sTodayAt = now;
                    sTodaySegStart = r.segStart;
                    seg = r.segStart;
                }
            }
            if (seg <= 0L || now <= seg) return 0L;
            return now - seg;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /**
     * 今天的休息统计。history.db 只读打开；文件不存在、表不存在或读取失败时返回全 0。
     */
    public static BreakStats breaksToday(Context c) {
        long now = System.currentTimeMillis();
        long day = startOfDay(now);
        synchronized (LOCK) {
            if (sBreaks != null && sBreaksDay == day
                    && now >= sBreaksAt && now - sBreaksAt < CACHE_MS) {
                return sBreaks;
            }
        }
        BreakStats s = readBreaks(c, day, addDays(day, 1));
        synchronized (LOCK) {
            sBreaks = s;
            sBreaksDay = day;
            sBreaksAt = now;
        }
        return s;
    }

    /**
     * 统计 [from, to) 内的休息记录，供昨天/区间视图使用；结果不做缓存。
     */
    public static BreakStats breaksBetween(Context c, long from, long to) {
        if (to <= from) return new BreakStats(0, 0, 0, 0, 0L, 0);
        return readBreaks(c, from, to);
    }

    /**
     * 查询某天某个小时（0..23）的前台应用明细。
     *
     * <p>dayStart 为该天本地 0 点的时间戳。查询窗口是 [hour-1h, hour+1h)：
     * 先用前一小时的事件还原进入小时边界时正在前台的应用，再只统计
     * [hour, hour+1) 内落在该小时的时长，跨小时的部分不会重复计入。
     * 多窗口场景只把最后 RESUMED 的应用算作前台，不叠加。
     *
     * <p>同一 (dayStart, hour) 30 秒内命中缓存；无权限、无事件或任何异常
     * 都返回空对象，不抛异常。
     */
    public static HourUse hourAt(Context c, long dayStart, int hour) {
        if (c == null || hour < 0 || hour > 23) return emptyHour(hour);
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (sHour != null && sHourDay == dayStart && sHourH == hour
                    && now >= sHourAt && now - sHourAt < CACHE_MS) {
                return sHour;
            }
        }
        HourUse h;
        try {
            h = computeHour(c, dayStart, hour);
        } catch (Throwable t) {
            h = emptyHour(hour);
        }
        synchronized (LOCK) {
            sHour = h;
            sHourDay = dayStart;
            sHourH = hour;
            sHourAt = now;
        }
        return h;
    }

    // ------------------------------------------------------------------
    // 事件采集与按天聚合
    // ------------------------------------------------------------------

    /** 一次计算的结果：每天的汇总，以及连续使用段起点（小于 0 表示当前不算连续用眼）。 */
    private static final class Result {
        final List<DayUse> days;
        final long segStart;

        Result(List<DayUse> days, long segStart) {
            this.days = days;
            this.segStart = segStart;
        }
    }

    /** 精简后的事件数组，避免为每条事件建对象。 */
    private static final class EventLog {
        long[] ts = new long[512];
        int[] type = new int[512];
        String[] pkg = new String[512];
        String[] cls = new String[512];
        int size;

        void add(long t, int ty, String p, String cl) {
            if (size == ts.length) grow();
            ts[size] = t;
            type[size] = ty;
            pkg[size] = p;
            cls[size] = cl;
            size++;
        }

        private void grow() {
            int cap = ts.length + (ts.length >> 1) + 16;
            ts = Arrays.copyOf(ts, cap);
            type = Arrays.copyOf(type, cap);
            pkg = Arrays.copyOf(pkg, cap);
            cls = Arrays.copyOf(cls, cap);
        }
    }

    /**
     * 计算最近 n 天：只查一次事件，再逐天重放。n <= MAX_DAYS。
     * 任何异常都退化成空数据。
     */
    private static Result compute(Context c, int n, long lastDayStart, long bound) {
        long now = System.currentTimeMillis();
        long[] starts = dayStarts(n, lastDayStart);
        List<DayUse> days = new ArrayList<DayUse>(n);
        EventLog log = null;
        try {
            UsageStatsManager usm = c == null ? null
                    : (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm != null && available(c)) {
                log = readEvents(usm, starts[0] - PRE_ROLL_MS, bound);
            }
        } catch (Throwable t) {
            log = null;
        }
        if (log == null) {
            for (int i = 0; i < n; i++) days.add(emptyDay(starts[i]));
            return new Result(days, -1L);
        }
        long segStart;
        boolean isToday = lastDayStart == startOfDay(now) && bound >= now - 1000L;
        try {
            segStart = isToday ? computeSegmentStart(log, now) : -1L;
        } catch (Throwable t) {
            segStart = -1L;
        }
        long continuous = (isToday && segStart > 0L && now > segStart) ? (now - segStart) : 0L;
        for (int i = 0; i < n; i++) {
            long end = (i == n - 1) ? bound : starts[i + 1];
            DayUse d;
            try {
                d = computeDay(c, log, starts[i], end, (i == n - 1) ? continuous : 0L);
            } catch (Throwable t) {
                d = emptyDay(starts[i]);
            }
            days.add(d);
        }
        return new Result(days, segStart);
    }

    /** 读取时间区间内的使用事件；只保留计算需要的几类。 */
    private static EventLog readEvents(UsageStatsManager usm, long from, long to) {
        EventLog log = new EventLog();
        if (to <= from) return log;
        UsageEvents events;
        try {
            events = usm.queryEvents(from, to);
        } catch (Throwable t) {
            return log;
        }
        if (events == null) return log;
        UsageEvents.Event e = new UsageEvents.Event();
        while (true) {
            try {
                if (!events.hasNextEvent()) break;
                if (!events.getNextEvent(e)) break;
            } catch (Throwable t) {
                break;
            }
            int t = e.getEventType();
            if (!handled(t)) continue;
            String pkg = null;
            String cls = null;
            if (t == UsageEvents.Event.ACTIVITY_RESUMED
                    || t == UsageEvents.Event.ACTIVITY_PAUSED
                    || t == UsageEvents.Event.ACTIVITY_STOPPED) {
                pkg = e.getPackageName();
                cls = e.getClassName();
            }
            log.add(e.getTimeStamp(), t, pkg, cls);
        }
        return log;
    }

    /** 是否为参与计算的几类事件。 */
    private static boolean handled(int t) {
        return t == UsageEvents.Event.ACTIVITY_RESUMED
                || t == UsageEvents.Event.ACTIVITY_PAUSED
                || t == UsageEvents.Event.ACTIVITY_STOPPED
                || t == UsageEvents.Event.SCREEN_INTERACTIVE
                || t == UsageEvents.Event.SCREEN_NON_INTERACTIVE
                || t == UsageEvents.Event.KEYGUARD_SHOWN
                || t == UsageEvents.Event.KEYGUARD_HIDDEN;
    }

    /**
     * 重放某一天的事件，得到亮屏时长、解锁次数、前台会话与各应用聚合。
     *
     * <p>事件从 dayStart - PRE_ROLL_MS 开始喂入，用来还原 0 点时已经在进行的
     * 亮屏段和前台会话；所有区间在统计时都按 [dayStart, dayEnd) 截断。
     */
    private static DayUse computeDay(Context c, EventLog log, long dayStart, long dayEnd,
                                     long continuousMs) {
        long totalFg = 0L;
        long longest = 0L;
        long screenOnMs = 0L;
        long unlockCount = 0L;
        boolean screenOn = false;
        boolean locked = false;
        long screenStart = 0L;
        long contStart = -1L;   // 连续用眼段起点（亮屏且未锁屏）
        long longestCont = 0L;  // 当天最长的连续用眼段
        long[] hourly = new long[24];
        String curPkg = null;
        String curCls = null;
        long curStart = 0L;
        HashMap<String, long[]> agg = new HashMap<String, long[]>();
        long from = dayStart - PRE_ROLL_MS;

        for (int i = 0; i < log.size; i++) {
            long ts = log.ts[i];
            if (ts < from) continue;
            if (ts >= dayEnd) break;
            int t = log.type[i];
            if (t == UsageEvents.Event.ACTIVITY_RESUMED) {
                if (screenOn && !locked && contStart < 0L) contStart = ts;
                String p = log.pkg[i];
                if (p == null || p.isEmpty() || !screenOn || locked) continue;
                String cls = log.cls[i];
                if (curPkg == null) {
                    curPkg = p;
                    curCls = cls;
                    curStart = ts;
                } else if (!p.equals(curPkg)) {
                    long len = accountSession(agg, hourly, curPkg, curStart, ts, dayStart, dayEnd);
                    totalFg += len;
                    if (len > longest) longest = len;
                    curPkg = p;
                    curCls = cls;
                    curStart = ts;
                } else {
                    // 同一个应用再次 RESUMED：应用内部换页，会话继续，只更新页面类名。
                    curCls = cls;
                }
            } else if (t == UsageEvents.Event.ACTIVITY_PAUSED
                    || t == UsageEvents.Event.ACTIVITY_STOPPED) {
                if (curPkg != null && curPkg.equals(log.pkg[i])) {
                    String cls = log.cls[i];
                    boolean samePage = curCls == null || cls == null || curCls.equals(cls);
                    if (samePage && !resumeSoon(log, i, dayEnd)) {
                        long len = accountSession(agg, hourly, curPkg, curStart, ts, dayStart, dayEnd);
                        totalFg += len;
                        if (len > longest) longest = len;
                        curPkg = null;
                        curCls = null;
                    }
                }
            } else if (t == UsageEvents.Event.SCREEN_INTERACTIVE) {
                if (!screenOn) {
                    screenOn = true;
                    screenStart = ts;
                }
                if (!locked) contStart = ts;
            } else if (t == UsageEvents.Event.SCREEN_NON_INTERACTIVE) {
                long seg = segmentLen(contStart, ts, dayStart, dayEnd);
                if (seg > longestCont) longestCont = seg;
                contStart = -1L;
                if (screenOn) {
                    screenOnMs += overlap(screenStart, ts, dayStart, dayEnd);
                    screenOn = false;
                }
                if (curPkg != null) {
                    long len = accountSession(agg, hourly, curPkg, curStart, ts, dayStart, dayEnd);
                    totalFg += len;
                    if (len > longest) longest = len;
                    curPkg = null;
                    curCls = null;
                }
            } else if (t == UsageEvents.Event.KEYGUARD_SHOWN) {
                // 锁屏后不再算前台；亮屏区间仍按 SCREEN_NON_INTERACTIVE 结束。
                locked = true;
                long seg = segmentLen(contStart, ts, dayStart, dayEnd);
                if (seg > longestCont) longestCont = seg;
                contStart = -1L;
                if (curPkg != null) {
                    long len = accountSession(agg, hourly, curPkg, curStart, ts, dayStart, dayEnd);
                    totalFg += len;
                    if (len > longest) longest = len;
                    curPkg = null;
                    curCls = null;
                }
            } else if (t == UsageEvents.Event.KEYGUARD_HIDDEN) {
                locked = false;
                if (screenOn) contStart = ts;
                if (ts >= dayStart) unlockCount++;
            }
        }

        // 收尾：还在亮屏/还在前台的部分算到 dayEnd（今天就是 now）。
        if (screenOn) {
            screenOnMs += overlap(screenStart, dayEnd, dayStart, dayEnd);
        }
        if (curPkg != null) {
            long len = accountSession(agg, hourly, curPkg, curStart, dayEnd, dayStart, dayEnd);
            totalFg += len;
            if (len > longest) longest = len;
        }
        if (screenOnMs < 0L) screenOnMs = 0L;
        long tail = segmentLen(contStart, dayEnd, dayStart, dayEnd);
        if (tail > longestCont) longestCont = tail;
        return new DayUse(dayStart, screenOnMs, unlockCount, totalFg, longest,
                continuousMs, longestCont, buildApps(c, agg), hourly);
    }

    /** 连续用眼段落在 [dayStart, dayEnd) 内的长度；起点无效或跨日截断后为空时返回 0。 */
    private static long segmentLen(long start, long end, long dayStart, long dayEnd) {
        if (start <= 0L || end <= start) return 0L;
        long s = Math.max(start, dayStart);
        long e = Math.min(end, dayEnd);
        return e > s ? e - s : 0L;
    }

    /**
     * 计算某小时的明细：查询 [hour-1h, hour+1h) 的事件并重放，只统计目标小时内的时长。
     * 前一小时用来还原小时边界时的前台应用；任何异常都由 hourAt 兜底。
     */
    private static HourUse computeHour(Context c, long dayStart, int hour) {
        long hourStart = addHours(dayStart, hour);
        long hourEnd = addHours(hourStart, 1);
        if (hourEnd <= hourStart) return emptyHour(hour);
        UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null || !available(c)) return emptyHour(hour);
        EventLog log = readEvents(usm, addHours(hourStart, -1), hourEnd);
        HashMap<String, long[]> agg = new HashMap<String, long[]>();
        long[] hourly = new long[24];
        // 回看窗口起点默认按亮屏处理：若屏幕在窗口开始前就已点亮，窗口里通常
        // 不会有 SCREEN_INTERACTIVE 事件；出现 SCREEN_NON_INTERACTIVE 会覆盖这个默认值。
        boolean screenOn = true;
        boolean locked = false;
        String curPkg = null;
        String curCls = null;
        long curStart = 0L;
        long total = 0L;
        int unlocks = 0;
        for (int i = 0; i < log.size; i++) {
            long ts = log.ts[i];
            if (ts >= hourEnd) break;
            int t = log.type[i];
            if (t == UsageEvents.Event.ACTIVITY_RESUMED) {
                String p = log.pkg[i];
                if (p == null || p.isEmpty() || !screenOn || locked) continue;
                String cls = log.cls[i];
                if (curPkg == null) {
                    curPkg = p;
                    curCls = cls;
                    curStart = ts;
                } else if (!p.equals(curPkg)) {
                    // 多窗口只认最后 RESUMED 的应用：切换时结算上一个，不叠加。
                    total += accountSession(agg, hourly, curPkg, curStart, ts, hourStart, hourEnd);
                    curPkg = p;
                    curCls = cls;
                    curStart = ts;
                } else {
                    curCls = cls;
                }
            } else if (t == UsageEvents.Event.ACTIVITY_PAUSED
                    || t == UsageEvents.Event.ACTIVITY_STOPPED) {
                if (curPkg != null && curPkg.equals(log.pkg[i])) {
                    String cls = log.cls[i];
                    boolean samePage = curCls == null || cls == null || curCls.equals(cls);
                    if (samePage && !resumeSoon(log, i, hourEnd)) {
                        total += accountSession(agg, hourly, curPkg, curStart, ts,
                                hourStart, hourEnd);
                        curPkg = null;
                        curCls = null;
                    }
                }
            } else if (t == UsageEvents.Event.SCREEN_INTERACTIVE) {
                screenOn = true;
            } else if (t == UsageEvents.Event.SCREEN_NON_INTERACTIVE) {
                screenOn = false;
                if (curPkg != null) {
                    total += accountSession(agg, hourly, curPkg, curStart, ts,
                            hourStart, hourEnd);
                    curPkg = null;
                    curCls = null;
                }
            } else if (t == UsageEvents.Event.KEYGUARD_SHOWN) {
                locked = true;
                if (curPkg != null) {
                    total += accountSession(agg, hourly, curPkg, curStart, ts,
                            hourStart, hourEnd);
                    curPkg = null;
                    curCls = null;
                }
            } else if (t == UsageEvents.Event.KEYGUARD_HIDDEN) {
                locked = false;
                if (ts >= hourStart) unlocks++;
            }
        }
        if (curPkg != null) {
            total += accountSession(agg, hourly, curPkg, curStart, hourEnd,
                    hourStart, hourEnd);
        }
        if (total > 3600000L) total = 3600000L;
        if (total < 0L) total = 0L;
        return new HourUse(hour, total, unlocks, buildApps(c, agg));
    }

    /** 空的小时明细，保证界面拿到的对象永远非 null。 */
    private static HourUse emptyHour(int hour) {
        return new HourUse(hour, 0L, 0, Collections.<AppUse>emptyList());
    }

    /**
     * 暂停后 3 秒内同一页面又恢复，视为同一次会话（例如被系统弹窗短暂顶掉）。
     */
    private static boolean resumeSoon(EventLog log, int i, long dayEnd) {
        String pkg = log.pkg[i];
        String cls = log.cls[i];
        long t0 = log.ts[i];
        if (pkg == null) return false;
        for (int j = i + 1; j < log.size; j++) {
            long ts = log.ts[j];
            if (ts >= dayEnd) return false;
            if (ts - t0 > SAME_PKG_MERGE_MS) return false;
            int t = log.type[j];
            if (t == UsageEvents.Event.ACTIVITY_RESUMED) {
                return pkg.equals(log.pkg[j])
                        && (cls == null || log.cls[j] == null || cls.equals(log.cls[j]));
            }
            if (t == UsageEvents.Event.SCREEN_NON_INTERACTIVE
                    || t == UsageEvents.Event.KEYGUARD_SHOWN) {
                return false;
            }
        }
        return false;
    }

    /**
     * 计算当前连续使用段的起点：屏幕亮着且未锁屏，只有灭屏或锁屏才重置。
     * 返回小于 0 表示当前不在连续使用中。
     */
    private static long computeSegmentStart(EventLog log, long now) {
        boolean screenOn = false;
        boolean locked = false;
        long seg = -1L;
        for (int i = 0; i < log.size; i++) {
            long ts = log.ts[i];
            if (ts > now) break;
            int t = log.type[i];
            if (t == UsageEvents.Event.SCREEN_INTERACTIVE) {
                screenOn = true;
                if (!locked) seg = ts;
            } else if (t == UsageEvents.Event.SCREEN_NON_INTERACTIVE) {
                screenOn = false;
                seg = -1L;
            } else if (t == UsageEvents.Event.KEYGUARD_SHOWN) {
                locked = true;
                seg = -1L;
            } else if (t == UsageEvents.Event.KEYGUARD_HIDDEN) {
                locked = false;
                if (screenOn) seg = ts;
            } else if (t == UsageEvents.Event.ACTIVITY_RESUMED) {
                if (screenOn && !locked && seg < 0L) seg = ts;
            }
        }
        if (!screenOn || locked) return -1L;
        return seg;
    }

    // ------------------------------------------------------------------
    // 休息历史（history.db）只读统计
    // ------------------------------------------------------------------

    /**
     * 只读统计 [from, to) 内的休息记录。
     * 表结构：hist(ts, status, breakSec, earlyExit...)，只取需要的列。
     */
    private static BreakStats readBreaks(Context c, long from, long to) {
        int total = 0;
        int completed = 0;
        int early = 0;
        int skipped = 0;
        long breakSec = 0L;
        SQLiteDatabase db = null;
        Cursor cur = null;
        try {
            if (c == null) return new BreakStats(0, 0, 0, 0, 0L, 0);
            File f = c.getDatabasePath("history.db");
            if (f == null || !f.exists()) return new BreakStats(0, 0, 0, 0, 0L, 0);
            db = SQLiteDatabase.openDatabase(f.getPath(), null, SQLiteDatabase.OPEN_READONLY);
            if (db == null) return new BreakStats(0, 0, 0, 0, 0L, 0);
            cur = db.rawQuery(
                    "SELECT status, earlyExit, breakSec FROM hist"
                            + " WHERE ts >= ? AND ts < ?"
                            + " AND (status IS NULL OR status <> 'quiet')",
                    new String[]{String.valueOf(from), String.valueOf(to)});
            if (cur != null) {
                while (cur.moveToNext()) {
                    total++;
                    String st = cur.getString(0);
                    if ("ok".equals(st)) completed++;
                    if ("skipped".equals(st)) skipped++;
                    if (cur.getInt(1) == 1) early++;
                    int sec = cur.getInt(2);
                    if (sec > 0) breakSec += sec;
                }
            }
        } catch (Throwable t) {
            // 只读统计失败就当作今天没有记录，界面显示空态。
        } finally {
            if (cur != null) {
                try { cur.close(); } catch (Throwable ignored) { }
            }
            if (db != null) {
                try { db.close(); } catch (Throwable ignored) { }
            }
        }
        int base = total - skipped;
        int full = Math.max(0, completed - early);
        int rate = base > 0 ? (int) Math.round(full * 100.0 / base) : 0;
        return new BreakStats(total, completed, early, skipped, breakSec, rate);
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 某个区间与某一天的交集长度；没有交集返回 0。 */
    private static long overlap(long start, long end, long dayStart, long dayEnd) {
        long s = Math.max(start, dayStart);
        long e = Math.min(end, dayEnd);
        return e > s ? e - s : 0L;
    }

    /** 记一次前台会话，返回落在当天内的时长。 */
    private static long accountSession(HashMap<String, long[]> agg, long[] hourly,
                                       String pkg, long start, long end,
                                       long dayStart, long dayEnd) {
        if (pkg == null || pkg.isEmpty()) return 0L;
        long len = overlap(start, end, dayStart, dayEnd);
        if (len <= 0L) return 0L;
        long hs = Math.max(start, dayStart);
        long he = Math.min(end, dayEnd);
        while (hs < he) {
            int idx = (int) ((hs - dayStart) / 3600000L);
            if (idx < 0) idx = 0;
            if (idx > 23) idx = 23;
            long hourEnd = dayStart + (idx + 1L) * 3600000L;
            long segEnd = Math.min(he, hourEnd);
            if (segEnd > hs) hourly[idx] += segEnd - hs;
            hs = segEnd;
        }
        long[] v = agg.get(pkg);
        if (v == null) {
            v = new long[2];
            agg.put(pkg, v);
        }
        v[0] += len;
        v[1]++;
        return len;
    }

    /** 把按包名聚合的结果转成列表：解析应用名、按时长降序。 */
    private static List<AppUse> buildApps(Context c, HashMap<String, long[]> agg) {
        if (agg.isEmpty()) return Collections.emptyList();
        PackageManager pm = c == null ? null : c.getPackageManager();
        List<AppUse> list = new ArrayList<AppUse>(agg.size());
        for (Map.Entry<String, long[]> e : agg.entrySet()) {
            long[] v = e.getValue();
            if (v[0] <= 0L) continue;
            int sessions = v[1] > Integer.MAX_VALUE
                    ? Integer.MAX_VALUE : (int) v[1];
            list.add(new AppUse(e.getKey(), labelOf(pm, e.getKey()), v[0], sessions));
        }
        Collections.sort(list, new Comparator<AppUse>() {
            @Override
            public int compare(AppUse a, AppUse b) {
                if (a.ms != b.ms) return a.ms > b.ms ? -1 : 1;
                return a.pkg.compareTo(b.pkg);
            }
        });
        return Collections.unmodifiableList(list);
    }

    /** 应用名；取不到就回退包名。 */
    private static String labelOf(PackageManager pm, String pkg) {
        if (pm == null) return pkg;
        synchronized (LABEL_CACHE) {
            String cached = LABEL_CACHE.get(pkg);
            if (cached != null) return cached;
        }
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null) {
                String s = cs.toString();
                if (!s.isEmpty()) {
                    synchronized (LABEL_CACHE) {
                        if (LABEL_CACHE.size() < 512) LABEL_CACHE.put(pkg, s);
                    }
                    return s;
                }
            }
        } catch (Throwable t) {
            // 包被卸载或不可见时回退包名。
        }
        return pkg;
    }

    /** 当天本地 0 点。 */
    private static long startOfDay(long ms) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ms);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    /** 在本地时间上移动若干小时（按日历处理夏令时）。 */
    private static long addHours(long ms, int hours) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ms);
        cal.add(Calendar.HOUR_OF_DAY, hours);
        return cal.getTimeInMillis();
    }

    /** 在某个本地日界线的基础上前后移动若干天（自动处理夏令时）。 */
    private static long addDays(long dayStart, int delta) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(dayStart);
        cal.add(Calendar.DAY_OF_MONTH, delta);
        return cal.getTimeInMillis();
    }

    /** n 天的日界线，最后一个是 lastDayStart。 */
    private static long[] dayStarts(int n, long lastDayStart) {
        long[] out = new long[n];
        for (int i = 0; i < n; i++) {
            out[i] = addDays(lastDayStart, i - (n - 1));
        }
        return out;
    }

    /** 全 0 的一天，保证界面拿到的对象永远非 null。 */
    private static DayUse emptyDay(long dayStart) {
        return new DayUse(dayStart, 0L, 0L, 0L, 0L, 0L, 0L,
                Collections.<AppUse>emptyList(), new long[24]);
    }

    /** 系统事件没有数据时回退到本地归档；有实时数据时始终以实时数据为准。 */
    private static DayUse withArchive(Context c, DayUse live) {
        if (live == null) return null;
        if (hasUsage(live)) return live;
        try {
            DayUse archived = UsageArchive.loadDay(c, live.dayStart);
            if (archived != null) return archived;
        } catch (Throwable ignored) {
        }
        return live;
    }

    private static boolean hasUsage(DayUse d) {
        if (d == null) return false;
        if (d.screenOnMs > 0L || d.totalForegroundMs > 0L || d.unlockCount > 0L) return true;
        if (d.apps != null && !d.apps.isEmpty()) return true;
        if (d.hourlyMs != null) {
            for (int i = 0; i < d.hourlyMs.length; i++) {
                if (d.hourlyMs[i] > 0L) return true;
            }
        }
        return false;
    }
}
