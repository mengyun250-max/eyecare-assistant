package com.eyecare.app.usage;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * 应用使用趋势的本地按天归档（SQLite）。
 *
 * <p>只保存已经聚合好的日数据：亮屏、解锁、前台时长、最长会话、24 小时分布
 * 和分应用排行。归档只由 {@link UsageEngine} 写入，供系统历史事件不可用时回退读取。
 */
final class UsageArchive extends SQLiteOpenHelper {

    private static final String DB = "usage_archive.db";
    private static final int VERSION = 1;

    private static UsageArchive inst;

    private static synchronized UsageArchive get(Context c) {
        Context app = c.getApplicationContext();
        if (app == null) app = c;
        if (inst == null) inst = new UsageArchive(app);
        return inst;
    }

    private UsageArchive(Context c) {
        super(c, DB, null, VERSION);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE days(" +
                "day INTEGER PRIMARY KEY," +
                "screen_ms INTEGER NOT NULL DEFAULT 0," +
                "unlock_count INTEGER NOT NULL DEFAULT 0," +
                "foreground_ms INTEGER NOT NULL DEFAULT 0," +
                "longest_ms INTEGER NOT NULL DEFAULT 0," +
                "longest_continuous_ms INTEGER NOT NULL DEFAULT 0," +
                "hourly TEXT NOT NULL DEFAULT ''," +
                "updated_at INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE apps(" +
                "day INTEGER NOT NULL," +
                "pkg TEXT NOT NULL," +
                "label TEXT," +
                "ms INTEGER NOT NULL DEFAULT 0," +
                "sessions INTEGER NOT NULL DEFAULT 0," +
                "PRIMARY KEY(day, pkg))");
        db.execSQL("CREATE INDEX idx_usage_apps_day ON apps(day)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // 当前只有 v1 结构。
    }

    /** 保存一批日数据；没有任何使用记录的空日不写入，避免空结果覆盖已有归档。 */
    static void saveDays(Context c, List<UsageEngine.DayUse> days) {
        if (c == null || days == null || days.isEmpty()) return;
        SQLiteDatabase db = null;
        try {
            db = get(c).getWritableDatabase();
            db.beginTransaction();
            try {
                for (int i = 0; i < days.size(); i++) {
                    UsageEngine.DayUse d = days.get(i);
                    if (!hasUsage(d)) continue;
                    ContentValues v = new ContentValues();
                    v.put("day", d.dayStart);
                    v.put("screen_ms", d.screenOnMs);
                    v.put("unlock_count", d.unlockCount);
                    v.put("foreground_ms", d.totalForegroundMs);
                    v.put("longest_ms", d.longestSessionMs);
                    v.put("longest_continuous_ms", d.longestContinuousMs);
                    v.put("hourly", joinHours(d.hourlyMs));
                    v.put("updated_at", System.currentTimeMillis());
                    db.insertWithOnConflict("days", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                    db.delete("apps", "day=?", new String[]{String.valueOf(d.dayStart)});
                    if (d.apps != null) {
                        for (int j = 0; j < d.apps.size(); j++) {
                            UsageEngine.AppUse a = d.apps.get(j);
                            if (a == null || a.ms <= 0) continue;
                            ContentValues av = new ContentValues();
                            av.put("day", d.dayStart);
                            av.put("pkg", a.pkg == null ? "" : a.pkg);
                            av.put("label", a.label == null ? "" : a.label);
                            av.put("ms", a.ms);
                            av.put("sessions", a.sessions);
                            db.insertWithOnConflict("apps", null, av, SQLiteDatabase.CONFLICT_REPLACE);
                        }
                    }
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读取某一天的归档；没有记录时返回 null。 */
    static UsageEngine.DayUse loadDay(Context c, long dayStart) {
        if (c == null) return null;
        Cursor cur = null;
        Cursor ac = null;
        try {
            File f = c.getDatabasePath(DB);
            if (f == null || !f.exists()) return null;
            SQLiteDatabase db = get(c).getReadableDatabase();
            cur = db.rawQuery(
                    "SELECT screen_ms, unlock_count, foreground_ms, longest_ms," +
                            " longest_continuous_ms, hourly FROM days WHERE day=?",
                    new String[]{String.valueOf(dayStart)});
            if (cur == null || !cur.moveToFirst()) return null;
            long screen = cur.getLong(0);
            long unlock = cur.getLong(1);
            long foreground = cur.getLong(2);
            long longest = cur.getLong(3);
            long longestContinuous = cur.getLong(4);
            long[] hours = parseHours(cur.getString(5));
            cur.close();
            cur = null;

            List<UsageEngine.AppUse> apps = new ArrayList<UsageEngine.AppUse>();
            ac = db.rawQuery(
                    "SELECT pkg, label, ms, sessions FROM apps WHERE day=?" +
                            " ORDER BY ms DESC, pkg ASC",
                    new String[]{String.valueOf(dayStart)});
            if (ac != null) {
                while (ac.moveToNext()) {
                    String pkg = ac.getString(0);
                    String label = ac.getString(1);
                    long ms = ac.getLong(2);
                    int sessions = ac.getInt(3);
                    if (pkg == null || pkg.isEmpty() || ms <= 0) continue;
                    apps.add(new UsageEngine.AppUse(pkg,
                            label == null || label.isEmpty() ? pkg : label, ms, sessions));
                }
            }
            return new UsageEngine.DayUse(dayStart, screen, unlock, foreground, longest,
                    0L, longestContinuous, apps, hours);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (cur != null) {
                try { cur.close(); } catch (Throwable ignored) { }
            }
            if (ac != null) {
                try { ac.close(); } catch (Throwable ignored) { }
            }
        }
    }

    /** [from, to) 内最早有归档的本地 0 点；没有返回 -1。 */
    static long earliestDay(Context c, long from, long to) {
        if (c == null || to <= from) return -1L;
        Cursor cur = null;
        try {
            File f = c.getDatabasePath(DB);
            if (f == null || !f.exists()) return -1L;
            SQLiteDatabase db = get(c).getReadableDatabase();
            cur = db.rawQuery("SELECT MIN(day) FROM days WHERE day >= ? AND day < ?",
                    new String[]{String.valueOf(from), String.valueOf(to)});
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) {
                long v = cur.getLong(0);
                return v > 0L ? v : -1L;
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) {
                try { cur.close(); } catch (Throwable ignored) { }
            }
        }
        return -1L;
    }

    /**
     * [fromDayStart, toDayStart) 内每天是否有归档数据，按本地零点对齐；
     * 最多统计 4000 天，出错时返回对应长度的全 false。
     */
    static boolean[] daysInRange(Context c, long fromDayStart, long toDayStart) {
        if (c == null || toDayStart <= fromDayStart) return new boolean[0];
        long total = (toDayStart - fromDayStart) / 86400000L;
        if (total <= 0L) return new boolean[0];
        int n = (int) Math.min(total, 4000L);
        boolean[] out = new boolean[n];
        Cursor cur = null;
        try {
            File f = c.getDatabasePath(DB);
            if (f == null || !f.exists()) return out;
            SQLiteDatabase db = get(c).getReadableDatabase();
            cur = db.rawQuery("SELECT day FROM days WHERE day >= ? AND day < ?",
                    new String[]{String.valueOf(fromDayStart), String.valueOf(toDayStart)});
            if (cur != null) {
                while (cur.moveToNext()) {
                    long d = cur.getLong(0);
                    long idx = (d - fromDayStart) / 86400000L;
                    if (idx >= 0L && idx < n) out[(int) idx] = true;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) {
                try { cur.close(); } catch (Throwable ignored) { }
            }
        }
        return out;
    }

    /** 有归档数据的年份列表（升序，只含真实出现过数据的年份）。 */
    static int[] dataYears(Context c) {
        if (c == null) return new int[0];
        Cursor cur = null;
        List<Integer> years = new ArrayList<Integer>();
        try {
            File f = c.getDatabasePath(DB);
            if (f == null || !f.exists()) return new int[0];
            SQLiteDatabase db = get(c).getReadableDatabase();
            cur = db.rawQuery("SELECT day FROM days ORDER BY day ASC", null);
            if (cur != null) {
                Calendar cal = Calendar.getInstance();
                int last = -1;
                while (cur.moveToNext()) {
                    long d = cur.getLong(0);
                    if (d <= 0L) continue;
                    cal.setTimeInMillis(d);
                    int y = cal.get(Calendar.YEAR);
                    if (y != last) {
                        years.add(y);
                        last = y;
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) {
                try { cur.close(); } catch (Throwable ignored) { }
            }
        }
        int[] out = new int[years.size()];
        for (int i = 0; i < out.length; i++) out[i] = years.get(i);
        return out;
    }

    private static boolean hasUsage(UsageEngine.DayUse d) {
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

    private static String joinHours(long[] hours) {
        if (hours == null) return "";
        StringBuilder sb = new StringBuilder(96);
        int n = Math.min(24, hours.length);
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append(Math.max(0L, hours[i]));
        }
        return sb.toString();
    }

    private static long[] parseHours(String s) {
        long[] out = new long[24];
        if (s == null || s.isEmpty()) return out;
        String[] parts = s.split(",");
        int n = Math.min(24, parts.length);
        for (int i = 0; i < n; i++) {
            try {
                long v = Long.parseLong(parts[i].trim());
                out[i] = Math.max(0L, v);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }
}
