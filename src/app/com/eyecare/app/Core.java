package com.eyecare.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.PowerManager;
import android.app.KeyguardManager;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 配置读写 */
class Config {
    private static final String P = "eyecare";
    static final String DEF_TITLE = "休息一下，马上回来";
    static final String DEF_MESSAGE = "看向 6 米外，放松眼睛；保持自然眨眼，再回到屏幕。";
    boolean enabled = true;
    int interval = ReminderService.DEF_INTERVAL;   // 秒；默认 20 分钟（20-20-20）
    int breakSec = ReminderService.DEF_BREAK;      // 秒；默认 20 秒
    boolean pauseMedia = true;
    boolean forceRest = false;     // 休息不可跳过：开启后双击不关闭提醒
    boolean mediaCompat = false;   // PARTIAL 兼容模式（实验）：只暂停通知栏可控媒体
    boolean mediaCompatAck = false; // 是否已经看过兼容模式的风险确认
    boolean keepAlive = true;
    boolean hideRecent = false;   // 不在最近任务列表里显示
    String breakBg = "";          // 提醒页背景："" 无背景 | "img" 用图片
    String bgAuto = "";           // 图片切换方式："" 固定 | "seq" 顺序 | "random" 随机
    String bgCurrent = "";        // 固定模式下选中的图片文件名
    String bgFit = "cover";       // 填充方式：cover 填充 | fit 适应 | stretch 拉伸 | center 居中
    String uiStyle = "card";      // 提醒页样式：full 全屏 | card 卡片（默认卡片）
    String previewStyle = "";     // 轮播预览样式："" 拟真（跟随 uiStyle）| real 拟真 | image 图片（仅背景图）
    boolean quietOn = false;      // 免打扰时段：完全静默，不弹不响也不排期
    int quietDays = 0x7F;         // 适用日期：bit0=周一 … bit6=周日，0x7F 每天
    int quietStart = 22 * 60;     // 时段开始：0 点起的分钟数
    int quietEnd = 8 * 60;        // 时段结束：0 点起的分钟数；开始 > 结束 表示跨天
    boolean histAuto = false;      // 历史记录定时清理
    int histAt = 0;                // 清理时刻：0 点起的分钟数（默认 00:00）
    int histEvery = 0;             // 清理周期：0 = 每天，N = 每 N 天
    long histAtDone = 0;           // 上次清理的时间戳，用来判断这次该不该清
    boolean fullDigit = true;      // 全屏页是否显示倒计时数字（默认开）
    boolean fullTitle = true;      // 全屏页是否显示标题（默认开）
    boolean fullCaption = true;    // 全屏页是否显示说明文案（默认开）
    boolean cardBlur = false;     // 全屏页卡片底：false 清晰（默认）| true 磨砂模糊
    int bgIndex = 0;              // 顺序模式的游标   // 被最近任务划掉/一键清理后自动恢复
    String mode = "overlay";   // overlay | notify
    String title = DEF_TITLE;
    String message = DEF_MESSAGE;
    Set<String> whitelist = new HashSet<>();
    String fgSource = "auto";  // auto | a11y | usage
    boolean autoRestoreA11y = true;   // 无障碍被系统关掉时自动写回（需 WRITE_SECURE_SETTINGS）
    int fullTextAlpha = 82;           // 全屏页字体透明度（20~100，%），三个元素没单独设过时用这个
    // 全屏页自由排版：坐标是屏幕占比（0..1），指元素中心点
    float layNumX = 0.5f, layNumY = 0.24f;
    float layNumScale = 1f;
    int layNumColor = 0;              // 0 = 自动（有图白字 / 纯色底跟主题）
    float layCapX = 0.5f, layCapY = 0.80f;   // 旧整块文案位置（仅兼容读旧数据）
    float layCapScale = 1f;
    // 标题 / 文案拆成独立元素，各自可拖动、缩放、旋转
    float layTitleX = 0.5f, layTitleY = 0.755f, layTitleScale = 1f, layTitleRot = 0f;
    float layMsgX = 0.5f, layMsgY = 0.79f, layMsgScale = 1f, layMsgRot = 0f;
    float layNumRot = 0f;
    // 标题 / 文案竖排（数字不参与：竖着堆数字没法读）
    boolean layTitleVert = false, layMsgVert = false;
    /** 竖排列序：false 右起左行（传统，默认）/ true 左起右行 */
    boolean layTitleVertLTR = false, layMsgVertLTR = false;
    boolean layTitleShown = true, layMsgShown = true;   // 仅兼容旧数据；读入时一律按 true
    int layCapColor = 0;
    String layFont = "";              // "" = 内置 sans-serif-condensed
    // 三个元素各自覆盖透明度 / 颜色 / 字体：-1 与 "" 表示跟随上面的全局值，
    // 这样老配置升级后画面完全不变，只有用户动过的那个元素才单独生效。
    // 透明度：全局基线 fullTextAlpha + 每个元素相对它的偏移（0 = 完全跟随基线）。
    // 存偏移而不是绝对值，是为了让「提醒页的字体透明度」和「排版页的透明度滑块」
    // 成为同一条规则的两个入口：基线一动，三个元素一起动。
    int layNumAlphaOff = 0, layTitleAlphaOff = 0, layMsgAlphaOff = 0;
    int layTitleColor = -1, layMsgColor = -1;
    String layNumFont = "", layTitleFont = "", layMsgFont = "";
    // 排版编辑器里那个悬浮球的位置（占屏幕的比例）
    float edBallX = 0.88f, edBallY = 0.52f;
    long lastTick = 0L;
    long nextAt = 0L;

    /** 每张背景图各自的填充方式，没单独设过就回落到全局 bgFit */
    static String fitOf(Context c, String name) { return fitOf(c, name, false); }

    /**
     * 填充方式：竖屏存 fit_&lt;图&gt;，横屏存 fitL_&lt;图&gt;，横屏没设过就回落竖屏。
     * 这样同一张图在两个方向可以各自裁切（横屏「适应」不裁剪、竖屏「填充」铺满）。
     */
    static String fitOf(Context c, String name, boolean land) {
        // 老数据（没有 fit_ 记录）回落到全局 bgFit，避免升级后用户设的填充方式丢失
        String def = load(c, null).bgFit;
        if (def == null || def.isEmpty()) def = "cover";
        if (name == null || name.isEmpty()) return def;
        SharedPreferences sp = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        String v;
        if (land) {
            v = sp.getString("fitL_" + name, null);
            if (v == null) v = sp.getString("fit_" + name, def);   // 横屏没设过：沿用竖屏
        } else {
            v = sp.getString("fit_" + name, def);
        }
        // 「居中」已下线：老数据统一按「适应」处理，避免出现一个选不中的空选项
        if (BgRender.CENTER.equals(v)) v = BgRender.FIT;
        return v;
    }

    static void setFit(Context c, String name, String fit) { setFit(c, name, false, fit); }

    static void setFit(Context c, String name, boolean land, String fit) {
        if (name == null || name.isEmpty()) return;
        c.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
                .putString((land ? "fitL_" : "fit_") + name,
                        fit == null ? "cover" : fit).apply();
    }

    /** 无图（纯色底）时用的层名：纯色底就是一张"图"，不再借全局当它的层 */
    static final String SOLID = "__solid__";

    /**
     * 一次性迁移：老的全局排版键（layNumX…）搬进模板层（T.numX…）。
     * 迁移前把整份 prefs 备份到外部目录，出问题能对照回滚。
     */
    /**
     * 一次性迁移：把「恰好等于上个默认值」的元素坐标换成新默认。
     * 只匹配 层(L./LH.) 与 模板(T./TH.) 里 numY=0.24、msgY=0.79 这两种值，
     * 用户拖过的其它值一律不动。
     */
    static void migrateDefaults2(Context c) {
        SharedPreferences sp = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        if (sp.getBoolean("layDefV2", false)) return;
        SharedPreferences.Editor e = sp.edit();
        int n = 0;
        for (java.util.Map.Entry<String, ?> en : sp.getAll().entrySet()) {
            String k = en.getKey();
            if (k == null) continue;
            Object v = en.getValue();
            if (!(v instanceof Float)) continue;
            float f = (Float) v;
            if (k.endsWith(Layout.NUM_Y) && Math.abs(f - 0.24f) < 1e-4f) { e.putFloat(k, 0.215f); n++; }
            else if (k.endsWith(Layout.MSG_Y) && Math.abs(f - 0.79f) < 1e-4f) { e.putFloat(k, 0.81f); n++; }
        }
        e.putBoolean("layDefV2", true);
        e.apply();
        android.util.Log.i("eyecare-lay", "migrateDefaults2: " + n + " keys");
    }

    static void migrate(Context c) {
        migrateRhythm(c);     // 默认节奏改成 20-20-20，自带一次性开关
        migrateAlphaOff(c);   // 自带一次性开关，和下面的 storeV2 迁移互不影响
        migrateDefaults2(c);  // 新默认坐标（numY 0.215 / msgY 0.81）应用到旧数据
        SharedPreferences sp = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        if (sp.getBoolean("storeV2", false)) return;
        try {
            java.io.File dir = c.getExternalFilesDir(null);
            if (dir != null) {
                StringBuilder sb = new StringBuilder();
                java.util.Map<String, ?> all = sp.getAll();
                for (String k : new java.util.TreeSet<String>(all.keySet())) {
                    sb.append(k).append('=').append(all.get(k)).append('\n');
                }
                java.io.FileOutputStream out =
                        new java.io.FileOutputStream(new java.io.File(dir, "prefs-backup-v1.txt"));
                out.write(sb.toString().getBytes("UTF-8"));
                out.close();
            }
        } catch (Throwable ignored) { }
        SharedPreferences.Editor e = sp.edit();
        java.util.Map<String, ?> all = sp.getAll();
        for (String prop : Layout.ALL) {
            // 竖排是本版才有的属性：老全局里出现它们只可能是"某张图的排版被写进了全局"，
            // 属于要修掉的污染，不跟着迁移，模板保持横排。
            if (Layout.TITLE_VERT.equals(prop) || Layout.MSG_VERT.equals(prop)
                    || Layout.TITLE_VERT_LTR.equals(prop)
                    || Layout.MSG_VERT_LTR.equals(prop)) continue;
            String old = Layout.legacyGlobalKey(prop);
            if (old == null) continue;
            if (!all.containsKey(old) || all.containsKey(Layout.T + prop)) continue;
            Object v = all.get(old);
            String nk = Layout.T + prop;
            if (v instanceof Float) e.putFloat(nk, (Float) v);
            else if (v instanceof Integer) e.putInt(nk, (Integer) v);
            else if (v instanceof Boolean) e.putBoolean(nk, (Boolean) v);
            else if (v instanceof Long) e.putLong(nk, (Long) v);
            else e.putString(nk, v == null ? "" : v.toString());
        }
        e.putBoolean("storeV2", true);
        e.apply();
    }

    /**
     * 老版本把"每个元素的绝对透明度"存进 numAlpha/titleAlpha/msgAlpha（-1 表示跟随全局，
     * 另外文案在读取时还会被偷偷减 11）。这种存法只能各调各的，滑块之间不统一。
     * 现在统一成「全局基线 + 偏移」：偏移 = 老绝对值 - 当时的基线，
     * 所以迁移前后观感一模一样，但以后基线一动三个元素一起动。
     */
    /**
     * 清理旧版本残留在各张图里的 numAlpha / AlphaOff 历史脏数据：
     * 之前整份保存的 bug 把当时的 100% 写进了单图记录并换算成了 +18/+39 偏移，
     * 导致主页设了 61%，有旧记录的图打开却是 79% 或 100%，两张图滑块不一致。
     * 这里一次性清掉所有旧的 Alpha/AlphaOff 残留，让所有图片默认统一跟随主页的「字体透明度」。
     */
    /**
     * 出厂默认节奏从「5 分钟 / 30 秒」改成标准的 20-20-20（20 分钟 / 20 秒）。
     * 老版本一装就会把 300 / 30 写进 prefs，光改默认值对已经用过的设备无效，
     * 所以这里只迁移「仍是旧默认值」的设备：手动调过的值一律不动。
     */
    private static void migrateRhythm(Context c) {
        SharedPreferences sp = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        if (sp.getBoolean("rhythmV2", false)) return;
        SharedPreferences.Editor e = sp.edit();
        try {
            int iv = sp.getInt("intervalSec", sp.getInt("interval", 5) * 60);
            int bk = sp.getInt("breakSec", 30);
            if (iv == 300) {                      // 仍是老默认：5 分钟
                e.putInt("intervalSec", ReminderService.DEF_INTERVAL);
                e.putInt("interval", ReminderService.DEF_INTERVAL / 60);
                // 按新间隔重排下一次提醒，别让旧时间戳（30 秒后）提前响
                e.putLong("lastTick", 0L);
                e.putLong("nextAt", System.currentTimeMillis()
                        + ReminderService.DEF_INTERVAL * 1000L);
            }
            if (bk == 30) e.putInt("breakSec", ReminderService.DEF_BREAK);
        } catch (Throwable ignored) {
            // 类型被别的版本写坏时：跳过迁移，不改任何值
        }
        e.putBoolean("rhythmV2", true);
        e.apply();
    }

    private static void migrateAlphaOff(Context c) {
        SharedPreferences sp = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        if (sp.getBoolean("alphaCleanV4", false)) return;
        SharedPreferences.Editor e = sp.edit();
        for (String key : sp.getAll().keySet()) {
            if (key == null) continue;
            if (key.endsWith("Alpha") || key.endsWith("AlphaOff")) {
                if (key.startsWith(Layout.IMG) || key.startsWith(Layout.T)) {
                    e.remove(key);
                }
            }
        }
        e.putBoolean("alphaCleanV4", true);
        e.apply();
    }

    /** 主页拖动「字体透明度」全局滑块时：清掉各层单独的透明度偏移，让所有图片立刻统一到这个百分比 */
    static void clearAllAlphaOffsets(Context c) {
        SharedPreferences sp = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        SharedPreferences.Editor e = sp.edit();
        for (String key : sp.getAll().keySet()) {
            if (key != null && key.endsWith("AlphaOff")
                    && (key.startsWith(Layout.IMG) || key.startsWith(Layout.T))) {
                e.remove(key);
            }
        }
        e.apply();
    }

    /** 诊断用：哪些层有独立记录 */
    static String dumpLayouts(Context c) { return Layout.dump(c); }

    // Keep the existing deadline unless it or the current time falls inside quiet hours.
    static long reminderAt(Config c, long now, long due, int seconds) {
        long end = quietEndAt(c, now);
        long step = Math.max(10, seconds) * 1000L;
        if (end > 0) due = end + step;
        // If the next interval also lands in quiet hours, tickNow checks again.
        end = quietEndAt(c, due);
        return end == 0 ? due : end + step;
    }

    static long nextReminder(Config c, long now, int seconds) {
        return reminderAt(c, now, now + Math.max(10, seconds) * 1000L, seconds);
    }

    /** 现在是否落在免打扰时段里；开始 == 结束 视为没设 */
    static boolean inQuiet(Config c, long now) {
        if (c == null || !c.quietOn || c.quietStart == c.quietEnd) return false;
        long day = dayFloor(now);
        if (quietHit(c, day, now)) return true;
        // 跨天窗口：昨天的窗口也可能盖住今天凌晨
        return c.quietStart >= c.quietEnd && quietHit(c, day - 86400000L, now);
    }

    /** 以 anchor 这天为起点开的窗口，是否覆盖 now（并检查重复规则） */
    private static boolean quietHit(Config c, long anchor, long now) {
        long st = anchor + c.quietStart * 60000L;
        long en = anchor + c.quietEnd * 60000L;
        if (en <= st) en += 86400000L;
        if (now < st || now >= en) return false;
        return quietDayOn(c, anchor);
    }

    private static boolean quietDayOn(Config c, long anchor) {
        int mask = c.quietDays & 0x7F;
        if (mask == 0x7F) return true;
        if (mask == 0) return false;
        Calendar k = Calendar.getInstance();
        k.setTimeInMillis(anchor);
        int w = k.get(Calendar.DAY_OF_WEEK);   // 1=周日 … 7=周六
        int bit = (w + 5) % 7;                 // 周一=0 … 周日=6
        return (mask & (1 << bit)) != 0;
    }

    /** 适用日期的文案：每天 / 工作日 / 周末 / 周一、周三 / 每周 N 天 */
    static String daysLabel(int mask) {
        int m = mask & 0x7F;
        if (m == 0) return "未选择";
        if (m == 0x7F) return "每天";
        if (m == 0x1F) return "工作日";
        if (m == 0x60) return "周末";
        String[] n = {"一", "二", "三", "四", "五", "六", "日"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            if ((m & (1 << i)) == 0) continue;
            if (sb.length() > 0) sb.append('、');
            sb.append('周').append(n[i]);
        }
        return sb.length() == 0 ? "未选择" : sb.toString();
    }

    private static long dayFloor(long ts) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ts);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    /** 当前在免打扰时段里时，返回这段结束的时间戳；不在时段内返回 0 */
    static long quietEndAt(Config c, long now) {
        if (!inQuiet(c, now)) return 0L;
        long day = dayFloor(now);
        long[] anchors = c.quietStart >= c.quietEnd
                ? new long[]{day, day - 86400000L} : new long[]{day};
        for (long a : anchors) {
            long st = a + c.quietStart * 60000L;
            long en = a + c.quietEnd * 60000L;
            if (en <= st) en += 86400000L;
            if (now >= st && now < en) return en;
        }
        return 0L;
    }

    /** 下一个「时段开始」的毫秒时刻；按重复规则找最近的一天（最多看 7 天） */
    static long quietNextStart(Config c, long now) {
        if (c.quietStart == c.quietEnd) return 0L;
        long day = dayFloor(now);
        for (int i = 0; i < 8; i++) {
            long anchor = day + i * 86400000L;
            if (!quietDayOn(c, anchor)) continue;
            long start = dayFloor(anchor) + (c.quietStart / 60) * 3600000L
                    + (c.quietStart % 60) * 60000L;
            if (start > now) return start;
        }
        return 0L;
    }

    static int minuteOfDay(long ts) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ts);
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
    }

    // 1 = primary, 2 = focused non-PiP window.
    static int quietMatch(Config cfg, Foreground.Snap snap) {
        if (snap == null) return 0;
        if (snap.eligible && inWhitelist(cfg, snap.pkg)) return 1;
        return !snap.pip && Foreground.plausiblePkg(snap.focusedPkg)
                && inWhitelist(cfg, snap.focusedPkg) ? 2 : 0;
    }

    static boolean fallbackAllowed(Config cfg, long now, Foreground.Snap snap) {
        return !inQuiet(cfg, now) && snap != null && snap.eligible
                && quietMatch(cfg, snap) == 0;
    }

    static boolean inWhitelist(Config cfg, String fgPkg) {
        if (cfg == null || cfg.whitelist == null || fgPkg == null || fgPkg.isEmpty()) return false;
        if (cfg.whitelist.contains(fgPkg)) return true;
        for (String p : cfg.whitelist) {
            if (Util.sameApp(p, fgPkg)) return true;
        }
        return false;
    }

    /** kind: 0 数字 / 1 标题 / 2 文案 —— 该元素实际生效的透明度（%，20~100） */
    static int alphaPct(Config c, int kind) {
        int v = c.fullTextAlpha + alphaOff(c, kind);
        if (v < 20) v = 20;
        if (v > 100) v = 100;
        return v;
    }

    /** 该元素相对全局基线的偏移（%）：排版页的滑块存的就是它 */
    static int alphaOff(Config c, int kind) {
        return kind == 0 ? c.layNumAlphaOff : kind == 1 ? c.layTitleAlphaOff : c.layMsgAlphaOff;
    }

    /** 该元素实际生效的颜色；0 = 自动（有图白字 / 纯色底跟主题） */
    static int colorOf(Config c, int kind) {
        if (kind == 0) return c.layNumColor;
        int v = kind == 1 ? c.layTitleColor : c.layMsgColor;
        // 旧字段用 -1 表示「没单独设过、跟文案色走」。这里必须只认 -1：
        // 任何带不透明度的颜色（0xFFRRGGBB）作为 int 都是负数，
        // 写成 v < 0 会把用户选的所有颜色都当成"没设过"，预设色板因此全部失效。
        return v == -1 ? c.layCapColor : v;
    }

    /** 该元素实际生效的字体 id；"" 表示内置窄体 */
    static String fontOf(Config c, int kind) {
        String v = kind == 0 ? c.layNumFont : kind == 1 ? c.layTitleFont : c.layMsgFont;
        if (v == null || v.isEmpty()) v = (c.layFont == null ? "" : c.layFont);
        return v;
    }

    static float scaleOf(Config c, int kind) {
        return kind == 0 ? c.layNumScale : kind == 1 ? c.layTitleScale : c.layMsgScale;
    }

    static float rotOf(Config c, int kind) {
        return kind == 0 ? c.layNumRot : kind == 1 ? c.layTitleRot : c.layMsgRot;
    }

    static boolean vertOf(Config c, int kind) {
        if (c == null || kind == 0) return false;
        return kind == 1 ? c.layTitleVert : c.layMsgVert;
    }

    /** 竖排时列往哪边生长：false 右起左行（默认）/ true 左起右行 */
    static boolean vertLtrOf(Config c, int kind) {
        if (c == null || kind == 0) return false;
        return kind == 1 ? c.layTitleVertLTR : c.layMsgVertLTR;
    }

    static float[] posOf(Config c, int kind) {
        return kind == 0 ? new float[]{c.layNumX, c.layNumY}
                : kind == 1 ? new float[]{c.layTitleX, c.layTitleY}
                : new float[]{c.layMsgX, c.layMsgY};
    }

    /** 把「bg 那层的排版 → 模板 → 出厂默认」逐属性填进 cfg（只读，不落盘） */
    static void readLayout(Context c, String bg, Config cfg) { readLayout(c, bg, cfg, false); }

    /**
     * @param land true = 读横屏那一套。横屏层没设过的属性会自动回落到竖屏层，
     *             所以没单独调过横屏的设备，横屏排版与竖屏完全一致。
     */
    static void readLayout(Context c, String bg, Config cfg, boolean land) {
        cfg.layNumX = Layout.f(c, bg, Layout.NUM_X, land);
        cfg.layNumY = Layout.f(c, bg, Layout.NUM_Y, land);
        cfg.layNumScale = Layout.f(c, bg, Layout.NUM_SCALE, land);
        cfg.layNumRot = Layout.f(c, bg, Layout.NUM_ROT, land);
        cfg.layNumColor = Layout.i(c, bg, Layout.NUM_COLOR, land);
        cfg.layNumAlphaOff = Layout.i(c, bg, Layout.NUM_ALPHA_OFF, land);
        cfg.layNumFont = Layout.s(c, bg, Layout.NUM_FONT, land);
        cfg.layTitleX = Layout.f(c, bg, Layout.TITLE_X, land);
        cfg.layTitleY = Layout.f(c, bg, Layout.TITLE_Y, land);
        cfg.layTitleScale = Layout.f(c, bg, Layout.TITLE_SCALE, land);
        cfg.layTitleRot = Layout.f(c, bg, Layout.TITLE_ROT, land);
        cfg.layTitleColor = Layout.i(c, bg, Layout.TITLE_COLOR, land);
        cfg.layTitleAlphaOff = Layout.i(c, bg, Layout.TITLE_ALPHA_OFF, land);
        cfg.layTitleFont = Layout.s(c, bg, Layout.TITLE_FONT, land);
        cfg.layTitleVert = Layout.b(c, bg, Layout.TITLE_VERT, land);
        cfg.layTitleVertLTR = Layout.b(c, bg, Layout.TITLE_VERT_LTR, land);
        cfg.layMsgX = Layout.f(c, bg, Layout.MSG_X, land);
        cfg.layMsgY = Layout.f(c, bg, Layout.MSG_Y, land);
        cfg.layMsgScale = Layout.f(c, bg, Layout.MSG_SCALE, land);
        cfg.layMsgRot = Layout.f(c, bg, Layout.MSG_ROT, land);
        cfg.layMsgColor = Layout.i(c, bg, Layout.MSG_COLOR, land);
        cfg.layMsgAlphaOff = Layout.i(c, bg, Layout.MSG_ALPHA_OFF, land);
        cfg.layMsgFont = Layout.s(c, bg, Layout.MSG_FONT, land);
        cfg.layMsgVert = Layout.b(c, bg, Layout.MSG_VERT, land);
        cfg.layMsgVertLTR = Layout.b(c, bg, Layout.MSG_VERT_LTR, land);
        cfg.layCapX = Layout.f(c, bg, Layout.CAP_X, land);
        cfg.layCapY = Layout.f(c, bg, Layout.CAP_Y, land);
        cfg.layCapScale = Layout.f(c, bg, Layout.CAP_SCALE, land);
        cfg.layCapColor = Layout.i(c, bg, Layout.CAP_COLOR, land);
        cfg.layFont = Layout.s(c, bg, Layout.FONT, land);
        String tt = Layout.s(c, bg, Layout.TITLE_TEXT, land);
        if (tt != null && !tt.isEmpty()) cfg.title = tt;
        String mt = Layout.s(c, bg, Layout.MSG_TEXT, land);
        if (mt != null && !mt.isEmpty()) cfg.message = mt;
        // ✕ 手柄已下线：旧配置里可能存了 false，这里一律按显示处理，避免元素被永久藏起来
        cfg.layTitleShown = true;
        cfg.layMsgShown = true;
        // 竖排感知默认：坐标没被任何一层定过时，给一套两块不重叠的位置
        if (cfg.layTitleVert) {
            if (!Layout.isSet(c, bg, Layout.TITLE_X, land)) cfg.layTitleX = 0.70f;
            if (!Layout.isSet(c, bg, Layout.TITLE_Y, land)) cfg.layTitleY = 0.44f;
        }
        if (cfg.layMsgVert) {
            if (!Layout.isSet(c, bg, Layout.MSG_X, land)) cfg.layMsgX = 0.30f;
            if (!Layout.isSet(c, bg, Layout.MSG_Y, land)) cfg.layMsgY = 0.40f;
        }
    }

    /**
     * 读出一份**只读视图**：设置 + 逐属性解析的排版（bg 那层 → 模板 → 出厂默认）。
     * 这里没有 save()：写入只走 Layout.put / Settings.put，一次只动一个属性，
     * 所以不可能出现"改一个属性把整份快照写到别的层"。
     * bg == null 表示只要设置与模板（设置页、卡片模式、服务逻辑用）。
     */
    static Config load(Context c, String bg) { return load(c, bg, false); }

    private static final Object CACHE_LOCK = new Object();
    private static volatile Config cache;
    private static volatile String cacheBg;
    private static volatile boolean cacheLand;

    static void invalidateCache() {
        cache = null;
    }

    /** @param land true = 排版按横屏那一套解析（其他字段与方向无关） */
    static Config load(Context c, String bg, boolean land) {
        Config hit = cache;
        if (hit != null && land == cacheLand
                && (bg == null ? cacheBg == null : bg.equals(cacheBg))) {
            return hit;
        }
        migrate(c);
        SharedPreferences sp = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        Config cfg = new Config();
        cfg.enabled = sp.getBoolean("enabled", true);
        // 老版本存的是分钟，第一次读新库时换算成秒
        cfg.interval = sp.getInt("intervalSec",
                sp.getInt("interval", ReminderService.DEF_INTERVAL / 60) * 60);
        if (cfg.interval < 10) cfg.interval = 10;
        if (cfg.interval > 86400) cfg.interval = 86400;
        cfg.breakSec = sp.getInt("breakSec", ReminderService.DEF_BREAK);
        if (cfg.breakSec < 5) cfg.breakSec = 5;
        if (cfg.breakSec > 3600) cfg.breakSec = 3600;
        cfg.pauseMedia = sp.getBoolean("pauseMedia", true);
        cfg.forceRest = sp.getBoolean("forceRest", false);
        cfg.mediaCompat = sp.getBoolean("mediaCompat", false);
        cfg.mediaCompatAck = sp.getBoolean("mediaCompatAck", false);
        cfg.keepAlive = sp.getBoolean("keepAlive", true);
        cfg.hideRecent = sp.getBoolean("hideRecent", false);
        cfg.breakBg = sp.getString("breakBg", "");
        cfg.bgAuto = sp.getString("bgAuto", "");
        cfg.bgCurrent = sp.getString("bgCurrent", "");
        cfg.bgFit = sp.getString("bgFit", "cover");
        cfg.uiStyle = sp.getString("uiStyle", "card");
        cfg.previewStyle = sp.getString("previewStyle", "");
        if (!"real".equals(cfg.previewStyle) && !"image".equals(cfg.previewStyle)) {
            cfg.previewStyle = "";
        }
        cfg.quietOn = sp.getBoolean("quietOn", false);
        int qd = sp.getInt("quietDays", -1);
        if (qd < 0) {
            // 旧版用的是 quietRepeat（0 每天 / 1 工作日 / 2 周末），首次升级时迁移
            int qr = sp.getInt("quietRepeat", 0);
            qd = qr == 1 ? 0x1F : (qr == 2 ? 0x60 : 0x7F);
        }
        cfg.quietDays = qd & 0x7F;
        cfg.quietStart = sp.getInt("quietStart", 22 * 60);
        cfg.quietEnd = sp.getInt("quietEnd", 8 * 60);
        if (cfg.quietStart < 0 || cfg.quietStart >= 1440) cfg.quietStart = 22 * 60;
        if (cfg.quietEnd < 0 || cfg.quietEnd >= 1440) cfg.quietEnd = 8 * 60;
        cfg.histAuto = sp.getBoolean("histAuto", false);
        cfg.histAt = sp.getInt("histAt", 0);
        cfg.histEvery = sp.getInt("histEvery", 0);
        cfg.histAtDone = sp.getLong("histAtDone", 0L);
        cfg.fullDigit = sp.getBoolean("fullDigit", true);
        cfg.fullTitle = sp.getBoolean("fullTitle", true);
        cfg.fullCaption = sp.getBoolean("fullCaption", true);
        // 一次性迁移：这一版起默认卡片，把老版本留下的 full 也切过来；只迁一次，之后手动切换有效
        if (!sp.getBoolean("uiStyleToCard", false)) {
            cfg.uiStyle = "card";
            sp.edit().putString("uiStyle", "card").putBoolean("uiStyleToCard", true).apply();
        }
        cfg.cardBlur = sp.getBoolean("cardBlur", false);
        cfg.bgIndex = sp.getInt("bgIndex", 0);
        cfg.mode = sp.getString("mode", "overlay");
        cfg.title = sp.getString("title", cfg.title);
        cfg.message = sp.getString("message", cfg.message);
        cfg.whitelist = new HashSet<>(sp.getStringSet("whitelist", new HashSet<String>()));
        cfg.fgSource = sp.getString("fgSource", "auto");
        cfg.autoRestoreA11y = sp.getBoolean("autoRestoreA11y", true);
        cfg.fullTextAlpha = sp.getInt("fullTextAlpha", 82);
        readLayout(c, bg, cfg, land);
        cfg.edBallX = sp.getFloat("edBallX", 0.88f);
        cfg.edBallY = sp.getFloat("edBallY", 0.52f);
        if (cfg.fullTextAlpha < 20) cfg.fullTextAlpha = 20;
        if (cfg.fullTextAlpha > 100) cfg.fullTextAlpha = 100;
        cfg.lastTick = sp.getLong("lastTick", 0);
        cfg.nextAt = sp.getLong("nextAt", 0);
        synchronized (CACHE_LOCK) {
            cache = cfg;
            cacheBg = bg;
            cacheLand = land;
        }
        return cfg;
    }

}

/**
 * 排版属性的唯一存储。
 *
 * 三层：L.<bg>.<prop>（这张图/这张底） → T.<prop>（模板） → 出厂默认（代码常量）。
 * 读：逐属性解析，某个属性没设过就跟随上一层，永远不受别的属性影响。
 * 写：Layout.put(c, bg, "titleX", x, "titleY", y) —— 只写传进来的那几个键，
 *     目标层由调用点显式给出（bg 为空 = 模板）。
 * 这一层不存在"把整份配置存下去"的 API，所以"改一个属性导致别的图/别的属性一起变"
 * 在类型层面就发生不了。
 */
class Layout {
    static final String T = "T.";
    static final String IMG = "L.";
    static final String BASE = "B.";   // 排版编辑器的持久化进场基线（防重建/杀进程丢回滚点）
    // ---- 横屏那一套 ----
    // 竖屏沿用上面的老前缀（老设备的排版天然就是竖屏，零迁移）；
    // 横屏用 TH. / LH.<图> / BH.<图>，**读的时候横屏层没有就回落竖屏层**，
    // 所以没单独调过横屏的设备，横屏行为与以前完全一致。
    static final String TL = "TH.";
    static final String IMGL = "LH.";
    static final String BASEL = "BH.";

    static String preOf(String bg, boolean land) {
        if (bg == null || bg.isEmpty()) return land ? TL : T;
        return (land ? IMGL : IMG) + bg + ".";
    }

    static String basePreOf(String bg, boolean land) {
        return (land ? BASEL : BASE) + bg + ".";
    }

    static final String NUM_X = "numX", NUM_Y = "numY", NUM_SCALE = "numScale",
            NUM_ROT = "numRot", NUM_ALPHA = "numAlpha", NUM_COLOR = "numColor",
            NUM_FONT = "numFont", NUM_ALPHA_OFF = "numAlphaOff";
    static final String TITLE_X = "titleX", TITLE_Y = "titleY", TITLE_SCALE = "titleScale",
            TITLE_ROT = "titleRot", TITLE_ALPHA = "titleAlpha", TITLE_COLOR = "titleColor",
            TITLE_FONT = "titleFont", TITLE_VERT = "titleVert",
            TITLE_ALPHA_OFF = "titleAlphaOff", TITLE_TEXT = "titleText";
    // 竖排的列序方向：false = 右起左行（传统竖排，默认）/ true = 左起右行
    static final String TITLE_VERT_LTR = "titleVertLtr", MSG_VERT_LTR = "msgVertLtr";
    static final String MSG_X = "msgX", MSG_Y = "msgY", MSG_SCALE = "msgScale",
            MSG_ROT = "msgRot", MSG_ALPHA = "msgAlpha", MSG_COLOR = "msgColor",
            MSG_FONT = "msgFont", MSG_VERT = "msgVert", MSG_ALPHA_OFF = "msgAlphaOff",
            MSG_TEXT = "msgText";
    static final String CAP_X = "capX", CAP_Y = "capY", CAP_SCALE = "capScale",
            CAP_COLOR = "capColor", FONT = "font";

    static final String[] ALL = {
            NUM_X, NUM_Y, NUM_SCALE, NUM_ROT, NUM_ALPHA, NUM_ALPHA_OFF, NUM_COLOR, NUM_FONT,
            TITLE_X, TITLE_Y, TITLE_SCALE, TITLE_ROT, TITLE_ALPHA, TITLE_ALPHA_OFF,
            TITLE_COLOR, TITLE_FONT, TITLE_VERT, TITLE_VERT_LTR, TITLE_TEXT,
            MSG_X, MSG_Y, MSG_SCALE, MSG_ROT, MSG_ALPHA, MSG_ALPHA_OFF, MSG_COLOR,
            MSG_FONT, MSG_VERT, MSG_VERT_LTR, MSG_TEXT,
            CAP_X, CAP_Y, CAP_SCALE, CAP_COLOR, FONT };

    /** 元素 + 属性后缀 → 属性名（编辑器里按 0 数字 / 1 标题 / 2 文案 取键） */
    static String propOf(int kind, String suffix) {
        return (kind == 0 ? "num" : kind == 1 ? "title" : "msg") + suffix;
    }

    /** 字体属性键：L.<bg>.numFont / T.titleFont / 老版 layFont 之类 */
    private static boolean isFontKey(String k) {
        if (k == null) return false;
        return "layFont".equals(k) || k.endsWith("Font") || k.endsWith(".font");
    }

    /** 有多少处（图片 / 模板 / 纯色底）正用着这个字体 —— 删除前拿来说清楚影响面 */
    static int countFont(Context c, String id) {
        if (id == null || id.isEmpty()) return 0;
        int n = 0;
        for (java.util.Map.Entry<String, ?> en : sp(c).getAll().entrySet()) {
            if (!isFontKey(en.getKey())) continue;
            Object v = en.getValue();
            if (v instanceof String && id.equals(v)) n++;
        }
        return n;
    }

    /**
     * 字体文件删掉后：把各层里指向它的字体键清掉（属性级删除 = 回落系统字体）。
     * 只删文件不清引用的话，画面仍按旧字体渲染、名字还挂在那里，就成了「删不干净」。
     */
    static int purgeFont(Context c, String id) {
        if (id == null || id.isEmpty()) return 0;
        SharedPreferences sp = sp(c);
        SharedPreferences.Editor e = sp.edit();
        int n = 0;
        for (java.util.Map.Entry<String, ?> en : sp.getAll().entrySet()) {
            if (!isFontKey(en.getKey())) continue;
            Object v = en.getValue();
            if (v instanceof String && id.equals(v)) {
                e.remove(en.getKey());
                n++;
            }
        }
        if (n > 0) e.apply();
        return n;
    }

    /** 老版本把排版存在这些全局键上，迁移时搬进 T. */
    static String legacyGlobalKey(String prop) {
        if (prop == null || prop.isEmpty()) return null;
        if (FONT.equals(prop)) return "layFont";
        return "lay" + Character.toUpperCase(prop.charAt(0)) + prop.substring(1);
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("eyecare", Context.MODE_PRIVATE);
    }

    private static Object factory(String p) {
        if (TITLE_VERT.equals(p) || MSG_VERT.equals(p)
                || TITLE_VERT_LTR.equals(p) || MSG_VERT_LTR.equals(p)) return Boolean.FALSE;
        if (NUM_ALPHA.equals(p) || TITLE_ALPHA.equals(p) || MSG_ALPHA.equals(p)) return -1;
        if (NUM_ALPHA_OFF.equals(p) || TITLE_ALPHA_OFF.equals(p)
                || MSG_ALPHA_OFF.equals(p)) return 0;
        if (NUM_COLOR.equals(p) || TITLE_COLOR.equals(p) || MSG_COLOR.equals(p)
                || CAP_COLOR.equals(p)) {
            return TITLE_COLOR.equals(p) || MSG_COLOR.equals(p) ? -1 : 0;
        }
        if (NUM_FONT.equals(p) || TITLE_FONT.equals(p) || MSG_FONT.equals(p)
                || FONT.equals(p) || TITLE_TEXT.equals(p) || MSG_TEXT.equals(p)) {
            return "";
        }
        if (NUM_SCALE.equals(p) || TITLE_SCALE.equals(p) || MSG_SCALE.equals(p)
                || CAP_SCALE.equals(p)) {
            return 1f;
        }
        if (NUM_ROT.equals(p) || TITLE_ROT.equals(p) || MSG_ROT.equals(p)) return 0f;
        if (NUM_X.equals(p)) return 0.5f;
        if (NUM_Y.equals(p)) return 0.215f;
        if (TITLE_X.equals(p) || MSG_X.equals(p) || CAP_X.equals(p)) return 0.5f;
        if (TITLE_Y.equals(p)) return 0.755f;  // 标题位置保持：图片下沿留一档
        if (MSG_Y.equals(p)) return 0.81f;   // 标题↔文案 0.055 屏高，不再挤在一起
        if (CAP_Y.equals(p)) return 0.80f;
        return 0f;
    }

    private static Object read(SharedPreferences sp, String k, Object def) {
        try {
            if (def instanceof Float) return sp.getFloat(k, (Float) def);
            if (def instanceof Integer) return sp.getInt(k, (Integer) def);
            if (def instanceof Boolean) return sp.getBoolean(k, (Boolean) def);
            if (def instanceof Long) return sp.getLong(k, (Long) def);
            return sp.getString(k, def == null ? "" : def.toString());
        } catch (Throwable t) {
            return def;   // 同一个键被别的版本写成了另一种类型：按默认值走，不要崩
        }
    }

    static Object get(Context c, String bg, String p) { return get(c, bg, p, false); }

    /**
     * 取属性。横屏的回落顺序：
     * LH.&lt;图&gt; → L.&lt;图&gt; → TH. → T. → 出厂默认
     * 也就是「这张图的横屏 → 这张图的竖屏 → 横屏模板 → 竖屏模板 → 默认」，
     * 没单独设过的属性自然沿用竖屏，永远不会出现空值。
     */
    static Object get(Context c, String bg, String p, boolean land) {
        SharedPreferences sp = sp(c);
        Object def = factory(p);
        if (bg != null && !bg.isEmpty()) {
            String k = (land ? IMGL : IMG) + bg + "." + p;
            if (sp.contains(k)) return read(sp, k, def);
            if (land) {
                String kp = IMG + bg + "." + p;
                if (sp.contains(kp)) return read(sp, kp, def);
            }
        }
        String tk = (land ? TL : T) + p;
        if (sp.contains(tk)) return read(sp, tk, def);
        if (land) {
            String tp = T + p;
            if (sp.contains(tp)) return read(sp, tp, def);
        }
        return def;
    }

    /** 这一层有没有任何一条排版记录 */
    static boolean hasRecord(Context c, String bg) { return hasRecord(c, bg, false); }

    static boolean hasRecord(Context c, String bg, boolean land) {
        if (bg == null || bg.isEmpty()) {
            String pre = land ? TL : T;
            for (String k : sp(c).getAll().keySet()) if (k != null && k.startsWith(pre)) return true;
            return false;
        }
        String pre = preOf(bg, land);
        for (String k : sp(c).getAll().keySet()) if (k != null && k.startsWith(pre)) return true;
        return false;
    }

    /** 这个属性有没有被任何一层真正设过（竖排默认坐标要用它判断） */
    static boolean isSet(Context c, String bg, String p) { return isSet(c, bg, p, false); }

    static boolean isSet(Context c, String bg, String p, boolean land) {
        SharedPreferences sp = sp(c);
        if (land) {
            if (bg != null && !bg.isEmpty() && sp.contains(IMGL + bg + "." + p)) return true;
            if (sp.contains(TL + p)) return true;
        }
        if (bg != null && !bg.isEmpty() && sp.contains(IMG + bg + "." + p)) return true;
        return sp.contains(T + p);
    }

    static float f(Context c, String bg, String p) { return (Float) get(c, bg, p); }

    static float f(Context c, String bg, String p, boolean land) { return (Float) get(c, bg, p, land); }

    static int i(Context c, String bg, String p) { return (Integer) get(c, bg, p); }

    static int i(Context c, String bg, String p, boolean land) { return (Integer) get(c, bg, p, land); }

    static boolean b(Context c, String bg, String p) { return (Boolean) get(c, bg, p); }

    static boolean b(Context c, String bg, String p, boolean land) { return (Boolean) get(c, bg, p, land); }

    static String s(Context c, String bg, String p) { return (String) get(c, bg, p); }

    static String s(Context c, String bg, String p, boolean land) { return (String) get(c, bg, p, land); }

    private static void putOne(SharedPreferences.Editor e, String k, Object v) {
        if (v instanceof Float) e.putFloat(k, (Float) v);
        else if (v instanceof Integer) e.putInt(k, (Integer) v);
        else if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
        else if (v instanceof Long) e.putLong(k, (Long) v);
        else e.putString(k, v == null ? "" : v.toString());
    }

    /** 写：bg 非空 = 这张图；空 = 模板。只动传入的那几个属性 */
    static void put(Context c, String bg, Object... kv) { putFor(c, bg, false, kv); }

    /**
     * @param land true = 写横屏那一套（竖屏层一个字都不动）。
     * 名字带 For 而不是重载 put：`put(c, bg, false, "x", v)` 会同时匹配两种
     * varargs 重载，编译期就歧义了。
     */
    static void putFor(Context c, String bg, boolean land, Object... kv) {
        if (kv == null || kv.length < 2) return;
        SharedPreferences.Editor e = sp(c).edit();
        String pre = preOf(bg, land);
        for (int i = 0; i + 1 < kv.length; i += 2) putOne(e, pre + kv[i], kv[i + 1]);
        e.apply();
        Config.invalidateCache();
    }

    /**
     * 开启编辑事务：如果还没有这张图的持久化基线 B.<bg>.*，就把当前 L.<bg>.* 原样存进去；
     * 如果已经存在（说明刚经历了切深色重建、或上次异常退出未结清），绝不覆盖，保留最初进场基线。
     * 用 B.<bg>.__open 标记事务已开启（哪怕进场时 L.<bg>.* 是空的也能区分）。
     */
    static void beginEdit(Context c, String bg) { beginEdit(c, bg, false); }

    static void beginEdit(Context c, String bg, boolean land) {
        if (bg == null || bg.isEmpty()) return;
        SharedPreferences sp = sp(c);
        String openKey = basePreOf(bg, land) + "__open";
        if (sp.contains(openKey)) return;
        SharedPreferences.Editor e = sp.edit();
        e.putBoolean(openKey, true);
        String lPre = preOf(bg, land);
        String bPre = basePreOf(bg, land);
        for (java.util.Map.Entry<String, ?> en : sp.getAll().entrySet()) {
            String k = en.getKey();
            if (k != null && k.startsWith(lPre)) {
                putOne(e, bPre + k.substring(lPre.length()), en.getValue());
            }
        }
        e.apply();
    }

    /** 提交编辑事务：保留当前 L.<bg>.*，清掉持久化基线 B.<bg>.* */
    static void commitEdit(Context c, String bg) { commitEdit(c, bg, false); }

    static void commitEdit(Context c, String bg, boolean land) {
        if (bg == null || bg.isEmpty()) return;
        SharedPreferences sp = sp(c);
        String bPre = basePreOf(bg, land);
        SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet()) {
            if (k != null && k.startsWith(bPre)) e.remove(k);
        }
        e.apply();
    }

    /** 回滚编辑事务：把 L.<bg>.* 还原成持久化基线 B.<bg>.*，再清掉基线 */
    static void rollbackEdit(Context c, String bg) { rollbackEdit(c, bg, false); }

    static void rollbackEdit(Context c, String bg, boolean land) {
        if (bg == null || bg.isEmpty()) return;
        SharedPreferences sp = sp(c);
        String openKey = basePreOf(bg, land) + "__open";
        if (!sp.contains(openKey)) return;
        String lPre = preOf(bg, land);
        String bPre = basePreOf(bg, land);
        java.util.HashMap<String, Object> snap = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, ?> en : sp.getAll().entrySet()) {
            String k = en.getKey();
            if (k != null && k.startsWith(bPre) && !k.equals(openKey)) {
                snap.put(k.substring(bPre.length()), en.getValue());
            }
        }
        SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet()) {
            if (k != null && (k.startsWith(lPre) || k.startsWith(bPre))) e.remove(k);
        }
        for (java.util.Map.Entry<String, Object> en : snap.entrySet()) {
            putOne(e, lPre + en.getKey(), en.getValue());
        }
        e.apply();
    }

    /** 当前 L.<bg>.* 相比进场基线 B.<bg>.* 有没有改动（侧滑返回时决定是否弹确认卡） */
    static boolean isDirty(Context c, String bg) { return isDirty(c, bg, false); }

    static boolean isDirty(Context c, String bg, boolean land) {
        if (bg == null || bg.isEmpty()) return false;
        SharedPreferences sp = sp(c);
        String openKey = basePreOf(bg, land) + "__open";
        if (!sp.contains(openKey)) return false;
        String lPre = preOf(bg, land);
        String bPre = basePreOf(bg, land);
        java.util.HashMap<String, Object> cur = new java.util.HashMap<>();
        java.util.HashMap<String, Object> base = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, ?> en : sp.getAll().entrySet()) {
            String k = en.getKey();
            if (k == null || k.equals(openKey)) continue;
            if (k.startsWith(lPre)) cur.put(k.substring(lPre.length()), en.getValue());
            else if (k.startsWith(bPre)) base.put(k.substring(bPre.length()), en.getValue());
        }
        return !cur.equals(base);
    }

    /** 取这一层的原样快照（取消编辑时用：整层恢复到进来之前） */
    static java.util.Map<String, Object> snapshot(Context c, String bg) { return snapshot(c, bg, false); }

    static java.util.Map<String, Object> snapshot(Context c, String bg, boolean land) {
        java.util.HashMap<String, Object> m = new java.util.HashMap<>();
        String pre = preOf(bg, land);
        for (java.util.Map.Entry<String, ?> en : sp(c).getAll().entrySet()) {
            String k = en.getKey();
            if (k != null && k.startsWith(pre)) m.put(k.substring(pre.length()), en.getValue());
        }
        return m;
    }

    /** 把这一层恢复成快照的样子（逐键写回，不碰别的层） */
    static void restore(Context c, String bg, java.util.Map<String, Object> snap) {
        restore(c, bg, false, snap);
    }

    static void restore(Context c, String bg, boolean land, java.util.Map<String, Object> snap) {
        reset(c, bg, land);
        if (snap == null || snap.isEmpty()) return;
        SharedPreferences.Editor e = sp(c).edit();
        String pre = preOf(bg, land);
        for (java.util.Map.Entry<String, Object> en : snap.entrySet()) {
            putOne(e, pre + en.getKey(), en.getValue());
        }
        e.apply();
    }

    /** 删掉这一层的单个属性，让它回落到上一层（例如恢复这张图的默认文案） */
    static void remove(Context c, String bg, String prop) { remove(c, bg, prop, false); }

    static void remove(Context c, String bg, String prop, boolean land) {
        sp(c).edit().remove(preOf(bg, land) + prop).apply();
    }

    /**
     * 这一层的"默认值"：横屏先看横屏模板 TH.，再看竖屏模板 T.，最后出厂默认。
     * 重置横屏属性时必须用它 —— 直接删键会回落到**竖屏这张图**的记录，
     * 那不是"默认"，那是"另一套排版"。
     */
    static Object template(Context c, String p, boolean land) {
        SharedPreferences sp = sp(c);
        Object def = factory(p);
        String tk = (land ? TL : T) + p;
        if (sp.contains(tk)) return read(sp, tk, def);
        if (land) {
            String tp = T + p;
            if (sp.contains(tp)) return read(sp, tp, def);
        }
        return def;
    }

    /**
     * 把这一层"物化"成一份完整记录：把当前生效值（含从竖屏/模板回落得到的值）
     * 按本层前缀写死。物化之后，另一层再怎么改都不会再影响这一层 —— 横竖两套才真正独立。
     *
     * 只对横屏层做：竖屏是最底层，它的回落链只往"模板 → 出厂默认"走，永远不会被横屏影响。
     * 写进去的就是当前生效值，所以画面零变化；幂等，重复调用不改变任何东西。
     * 已有未结清的编辑事务（BH.__open）时不动手，避免搅乱回滚基线。
     */
    static void materialize(Context c, String bg, boolean land) {
        if (!land || bg == null || bg.isEmpty()) return;
        SharedPreferences sp = sp(c);
        if (sp.contains(basePreOf(bg, true) + "__open")) return;
        String pre = preOf(bg, true);
        SharedPreferences.Editor e = sp.edit();
        for (String p : ALL) {
            if (sp.contains(pre + p)) continue;          // 本层已有的不动（幂等）
            putOne(e, pre + p, get(c, bg, p, true));
        }
        e.apply();
        // 填充方式同样分方向：横屏没设过时会沿用竖屏那一项，这里一起钉住
        if (!sp.contains("fitL_" + bg)) {
            String fit = Config.fitOf(c, bg, true);
            if (fit != null && !fit.isEmpty()) Config.setFit(c, bg, true, fit);
        }
    }

    /**
     * 重置单个属性：一律写回**当前出厂默认**。
     * 不能再"删键回落模板"——模板层 T./TH. 里可能存着上个版本的旧默认值（例如 titleY=0.72），
     * 它会挡住新版出厂默认，导致"恢复默认"看起来没生效。写死当前默认才能保证所见即所得。
     */
    static void resetProp(Context c, String bg, String p, boolean land) {
        if (bg == null || bg.isEmpty() || p == null) return;
        SharedPreferences.Editor e = sp(c).edit();
        putOne(e, preOf(bg, land) + p, factory(p));
        e.apply();
    }

    /** 恢复默认：只删这一层 */
    /** 只重置某一张图上某一个元素（0 数字 / 1 标题 / 2 文案）的全部属性，不动另外两个元素 */
    static void resetKind(Context c, String bg, int kind) { resetKind(c, bg, kind, false); }

    static void resetKind(Context c, String bg, int kind, boolean land) {
        if (bg == null || bg.isEmpty()) return;
        String elem = (kind == 0 ? "num" : kind == 1 ? "title" : "msg");
        String pre = preOf(bg, land) + elem;
        SharedPreferences sp = sp(c);
        SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet()) {
            if (k != null && k.startsWith(pre)) e.remove(k);
        }
        // 删空之后会回落到"竖屏层 → 模板层 → 出厂默认"，而模板层可能存着旧版本的默认值。
        // 直接把当前出厂默认写进这一层，重置才是真的回到默认（横竖都写）。
        String p2 = preOf(bg, land);
        for (String p : ALL) {
            if (!p.startsWith(elem)) continue;
            putOne(e, p2 + p, factory(p));
        }
        e.apply();
    }

    static void reset(Context c, String bg) { reset(c, bg, false); }

    static void reset(Context c, String bg, boolean land) {
        SharedPreferences sp = sp(c);
        SharedPreferences.Editor e = sp.edit();
        if (bg == null || bg.isEmpty()) {
            String pre = land ? TL : T;
            for (String k : sp.getAll().keySet()) {
                if (k != null && k.startsWith(pre)) e.remove(k);
            }
        } else {
            String pre = preOf(bg, land);
            for (String k : sp.getAll().keySet()) {
                if (k != null && k.startsWith(pre)) e.remove(k);
            }
            // 整层重置：直接把出厂默认写进这一层，避免回落到模板层里的旧默认值
            String p2 = preOf(bg, land);
            for (String p : ALL) putOne(e, p2 + p, factory(p));
        }
        e.apply();
    }

    /** 清掉所有图的独立记录（模板保留） */
    static void resetAll(Context c) {
        SharedPreferences sp = sp(c);
        SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet()) {
            if (k != null && k.startsWith(IMG)) e.remove(k);
        }
        e.apply();
    }

    /** 诊断：每层有几个属性、模板有几个 */
    static String dump(Context c) {
        SharedPreferences sp = sp(c);
        java.util.TreeMap<String, Integer> cnt = new java.util.TreeMap<>();
        for (String k : sp.getAll().keySet()) {
            if (k == null) continue;
            if (k.startsWith(T)) cnt.put("模板", cnt("模板", cnt) + 1);
            else if (k.startsWith(IMG)) {
                int dot = k.lastIndexOf('.');
                String bg = dot > 2 ? k.substring(2, dot) : k.substring(2);
                cnt.put(bg, cnt(bg, cnt) + 1);
            }
        }
        return "layers=" + cnt;
    }

    private static int cnt(String k, java.util.Map<String, Integer> m) {
        Integer v = m.get(k);
        return v == null ? 0 : v;
    }
}

/** 非排版的开关与内容：一律单键写入，没有"整份保存" */
class Settings {
    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("eyecare", Context.MODE_PRIVATE);
    }

    static void put(Context c, Object... kv) {
        if (kv == null || kv.length < 2) return;
        SharedPreferences.Editor e = sp(c).edit();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String k = (String) kv[i];
            Object v = kv[i + 1];
            if (v instanceof Float) e.putFloat(k, (Float) v);
            else if (v instanceof Integer) e.putInt(k, (Integer) v);
            else if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
            else if (v instanceof Long) e.putLong(k, (Long) v);
            else if (v instanceof Set) e.putStringSet(k, (Set<String>) v);
            else e.putString(k, v == null ? "" : v.toString());
        }
        e.apply();
        Config.invalidateCache();
    }

    static SharedPreferences prefs(Context c) { return sp(c); }
}

/** 一条历史记录 */
class HistRow {
    long ts;
    String pkg = "";
    String label = "";
    String status = "ok";      // ok | skipped | failed
    String reason = "";        // whitelist | screen_off | locked | no_foreground | session_gone
    int breakSec = 0;
    boolean earlyExit = false;
    String mode = "";          // overlay | notify | fallback（空 = 跳过/旧记录）

    String tailText() {
        if ("failed".equals(status)) return "失败";
        if ("quiet".equals(status)) return "quiet_now".equals(reason) ? "免打扰中" : "免打扰时段";
        if (earlyExit) return "提前结束";
        if ("skipped".equals(status)) {
            switch (reason == null ? "" : reason) {
                case "whitelist": return "免打扰跳过";
                case "screen_off": return "熄屏跳过";
                case "locked": return "锁屏跳过";
                case "no_foreground": return "未识别前台";
                default: return "已跳过";
            }
        }
        return null;
    }

    /** 这次护眼是怎么触发的：全屏 / 通知 / 降级 */
    String modeText() {
        switch (mode == null ? "" : mode) {
            case "overlay": return "全屏";
            case "notify": return "通知";
            case "fallback": return "降级";
            default: return null;
        }
    }

    /** 标题：有包名显示应用名；跳过且无包名时显示跳过原因 */
    String titleText(Context c) {
        if (pkg != null && !pkg.isEmpty()) return Util.appLabel(c, pkg);
        String t = tailText();
        return t != null ? t : "未识别应用";
    }
}

/** 历史记录（framework SQLite，不用 Room） */
class History extends SQLiteOpenHelper {
    private static final String DB = "history.db";
    private static History inst;

    private History(Context c) { super(c.getApplicationContext(), DB, null, 2); }

    static synchronized History get(Context c) {
        if (inst == null) inst = new History(c);
        return inst;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE hist(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, pkg TEXT," +
                " label TEXT, status TEXT, reason TEXT, breakSec INTEGER, earlyExit INTEGER," +
                " mode TEXT)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {
        // v1 → v2：补一列「触发模式」，老记录留空
        if (o < 2) {
            try { db.execSQL("ALTER TABLE hist ADD COLUMN mode TEXT"); } catch (Throwable ignored) { }
        }
    }

    void insert(HistRow r) {
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put("ts", r.ts);
            v.put("pkg", r.pkg == null ? "" : r.pkg);
            v.put("label", r.label == null ? "" : r.label);
            v.put("status", r.status);
            v.put("reason", r.reason == null ? "" : r.reason);
            v.put("breakSec", r.breakSec);
            v.put("earlyExit", r.earlyExit ? 1 : 0);
            v.put("mode", r.mode == null ? "" : r.mode);
            getWritableDatabase().insert("hist", null, v);
        } catch (Throwable t) { Log.w("eyecare", "insert hist", t); }
    }

    /** @param limit <=0 表示不限条数（历史记录不设上限，靠定时清理控制体积） */
    List<HistRow> recent(int limit) {
        List<HistRow> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("hist", null, null, null, null, null,
                "ts DESC", limit > 0 ? String.valueOf(limit) : null)) {
            while (c.moveToNext()) {
                HistRow r = new HistRow();
                r.ts = c.getLong(c.getColumnIndexOrThrow("ts"));
                r.pkg = c.getString(c.getColumnIndexOrThrow("pkg"));
                r.label = c.getString(c.getColumnIndexOrThrow("label"));
                r.status = c.getString(c.getColumnIndexOrThrow("status"));
                r.reason = c.getString(c.getColumnIndexOrThrow("reason"));
                r.breakSec = c.getInt(c.getColumnIndexOrThrow("breakSec"));
                r.earlyExit = c.getInt(c.getColumnIndexOrThrow("earlyExit")) == 1;
                int mi = c.getColumnIndex("mode");
                r.mode = mi >= 0 ? c.getString(mi) : "";
                out.add(r);
            }
        } catch (Throwable t) { Log.w("eyecare", "query hist", t); }
        return out;
    }

    void clear() {
        try { getWritableDatabase().execSQL("DELETE FROM hist"); } catch (Throwable ignored) { }
    }

    /** 今天 0 点（本地时区） */
    static long todayStart() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /**
     * 今天实际休息的总秒数：只累加 breakSec，跳过 / 通知模式的行本来就是 0，
     * 不需要再按 status 过滤；提前结束的行记的是已经走过的秒数，照样算。
     */
    int sumToday() {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COALESCE(SUM(breakSec),0) FROM hist WHERE ts >= ? AND (status IS NULL OR status <> 'quiet')",
                new String[]{String.valueOf(todayStart())})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } catch (Throwable t) { Log.w("eyecare", "sum hist", t); return 0; }
    }

    /** 今天这个时刻的时间戳（histAt = 0 点起的分钟数） */
    static long todayAt(int minutes) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, Math.max(0, Math.min(23, minutes / 60)));
        c.set(java.util.Calendar.MINUTE, Math.max(0, Math.min(59, minutes % 60)));
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /**
     * 到点自动清一次。开着提醒时服务每秒都会调它，所以不需要额外闹钟：
     * 只有在「今天该清的时刻已过、且今天还没清过」时才动数据库。
     * @return 真的清了返回 true
     */
    static boolean maybeClean(Context c) {
        try {
            Config cfg = Config.load(c, null);
            if (!cfg.histAuto) return false;
            long due = todayAt(cfg.histAt);
            long now = System.currentTimeMillis();
            if (now < due) return false;          // 还没到今天的点
            if (cfg.histAtDone >= due) return false;  // 今天的点已经清过
            // 周期 > 每天时，还要离上次清理够 N 天，避免刚清完第二天又清
            if (cfg.histEvery > 0 && cfg.histAtDone > 0
                    && now - cfg.histAtDone < (long) cfg.histEvery * 86400000L) return false;
            get(c).clear();
            Settings.put(c, "histAtDone", now);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 免打扰时段的时长（毫秒）：跨天按 +1440 分钟算 */
    static long quietSpanMs(Config c) {
        if (c == null || !c.quietOn) return 0L;
        int span = (c.quietEnd - c.quietStart + 1440) % 1440;
        return span <= 0 ? 0L : (long) span * 60000L;
    }

    /**
     * 免打扰时段落历史：服务每秒调一次。
     * 进入时段记下起止，结束（或中途关掉）时补一条 status=quiet 的记录，用 ts=开始时刻、breakSec=时长。
     */
    static void trackQuiet(Context c, Config cfg, long now) {
        try {
            long qe = Config.quietEndAt(cfg, now);
            android.content.SharedPreferences p = Settings.prefs(c);
            long start = p.getLong("quietHistStart", 0L);
            long end = p.getLong("quietHistEnd", 0L);
            if (qe > 0L && start > 0L && end > 0L && end <= qe - quietSpanMs(cfg)) {
                // The service slept through the gap between two separate windows.
                finishQuiet(c, start, end);
                start = 0L;
            }
            if (qe > 0L) {
                if (start > 0L && end != qe) {
                    Settings.put(c, "quietHistEnd", qe);
                }
                if (start <= 0L) {
                    long span = quietSpanMs(cfg);
                    if (span > 0L) {
                        // 历史记“实际生效”而不是配置窗口：到点开始用窗口起点；
                        // 如果是时段中途才启用/才被服务看到，就从这一刻算起。
                        long scheduled = qe - span;
                        long effective = (now - scheduled > 60000L) ? now : scheduled;
                        Settings.put(c, "quietHistStart", effective, "quietHistEnd", qe);
                    }
                }
                return;
            }
            if (start > 0L && end > 0L) {
                finishQuiet(c, start, Math.min(end, now));
                Settings.put(c, "quietHistStart", 0L, "quietHistEnd", 0L);
            }
        } catch (Throwable ignored) { }
    }

    private static void finishQuiet(Context c, long start, long end) {
        if (end <= start) return;
        HistRow row = new HistRow();
        row.ts = start;
        row.label = "免打扰";
        row.status = row.reason = "quiet";
        row.breakSec = (int) Math.min(86400L, (end - start) / 1000L);
        get(c).insert(row);
    }

    int countSkippedUnknown(List<HistRow> rows) {
        int n = 0;
        for (HistRow r : rows) {
            if ((r.pkg == null || r.pkg.isEmpty()) && !"skipped".equals(r.status)) n++;
        }
        return n;
    }
}

/** 屏幕/锁屏状态 */
class ScreenState {
    static String skipReason(Context c) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        if (pm != null && !pm.isInteractive()) return "screen_off";
        if (km != null && km.isKeyguardLocked()) return "locked";
        return null;
    }
}

/** 前台应用状态：无障碍台账优先，使用情况只做低置信度兜底。 */
class Foreground {
    /** 来源：台账/事件、使用记录。使用记录在无可靠窗口时兜底。 */
    enum Src { A11Y_TOP, A11Y_EVENT, USAGE_RESUMED }

    static final class Snap {
        final String pkg;
        final String cls;
        final Src src;
        final long at;
        final int win;
        final int display;
        final boolean multi;
        final boolean obscured;
        final boolean eligible;
        final String reason;
        final String focusedPkg;
        final boolean floating;
        final boolean pip;
        final boolean split;

        Snap(String pkg, String cls, Src src, long at, int win, int display,
             boolean multi, boolean obscured, boolean eligible, String reason,
             String focusedPkg, boolean floating, boolean pip, boolean split) {
            this.pkg = pkg;
            this.cls = cls;
            this.src = src;
            this.at = at;
            this.win = win;
            this.display = display;
            this.multi = multi;
            this.obscured = obscured;
            this.eligible = eligible;
            this.reason = reason;
            this.focusedPkg = focusedPkg;
            this.floating = floating;
            this.pip = pip;
            this.split = split;
        }

        String srcName() {
            if (src == Src.A11Y_TOP) return "a11y_top";
            if (src == Src.A11Y_EVENT) return "a11y_event";
            return "usage_resumed";
        }
    }

    private static volatile Snap snap;

    static void onTop(String pkg, String cls, int win, int display, boolean multi, boolean obscured,
                      String focusedPkg, boolean floating, boolean pip, boolean split) {
        if (pkg == null || pkg.isEmpty()) return;
        boolean ok = plausible(pkg);
        String focus = focusedPkg != null && focusedPkg.equals(pkg) ? null : focusedPkg;
        snap = new Snap(pkg, cls, Src.A11Y_TOP, System.currentTimeMillis(), win, display,
                multi, obscured, ok, ok ? null : "implausible", focus, floating, pip, split);
    }

    static void onEvent(String pkg, String cls) {
        if (pkg == null || pkg.isEmpty()) return;
        boolean ok = plausible(pkg);
        snap = new Snap(pkg, cls, Src.A11Y_EVENT, System.currentTimeMillis(), -1, 0,
                false, false, ok, ok ? null : "implausible", null, false, false, false);
    }

    /** 无障碍快照过期时，用使用记录补一次快照（只用于这类“保持过久”的兜底）。 */
    static void onUsage(String pkg) {
        if (pkg == null || pkg.isEmpty() || !plausible(pkg)) return;
        snap = new Snap(pkg, null, Src.USAGE_RESUMED, System.currentTimeMillis(), -1, 0,
                false, false, true, null, null, false, false, false);
    }

    static void onServiceReady() {
        snap = null;
        WindowLedger.reset();
        A11yEvents.reset();
        FgRing.reset();
    }

    static void onA11yGone() {
        snap = null;
        WindowLedger.reset();
        A11yEvents.reset();
    }

    static Snap snap() {
        return snap;
    }

    /**
     * 当前前台快照。无障碍状态只在服务存活时可信；没有无障碍时用 usage 状态机兜底。
     * usage 只做单窗口语义，窗口字段一律未知。
     */
    static Snap resolveSnap(Context c, String source) {
        boolean a11yOnly = "a11y".equals(source);
        boolean usageOnly = "usage".equals(source);
        if (!usageOnly && A11yService.isAlive()) {
            Snap s = snap;
            if (s != null) return s;
        }
        if (a11yOnly) return null;
        return usageSnap(c);
    }

    static String resolve(Context c, String source) {
        Snap s = resolveSnap(c, source);
        return s == null ? null : s.pkg;
    }

    static String fromA11y() {
        Snap s = snap;
        if (s == null) return null;
        return plausible(s.pkg) ? s.pkg : null;
    }

    /** 诊断/媒体兜底：usage 状态机当前包名。 */
    static String fromUsage(Context c) {
        Snap s = usageSnap(c);
        return s == null ? null : s.pkg;
    }

    /** usage-only 前台快照；单窗口语义，窗口字段一律未知。 */
    static Snap usageSnap(Context c) {
        return UsageState.snap(c);
    }

    /**
     * 单窗口 usage 前台状态机。
     *
     * <p>核心是“状态”而不是“回看窗口”：同应用长停留没有新 RESUMED 也保持 ACTIVE；
     * 切应用时新 RESUMED 优先，旧应用的 PAUSED/STOPPED 迟到不覆盖新状态；
     * 当前应用 PAUSED/STOPPED 有 1.5s 宽限，吸收应用内弹窗/换页造成的瞬时 pause。
     * 多窗口/PiP/悬浮窗不参与，统一按未知处理。
     */
    private static final class UsageState {
        private static final Object LOCK = new Object();
        private static final long LOOKBACK_MS = 48L * 3600L * 1000L;
        private static final long OVERLAP_MS = 60_000L;
        private static final long PAUSE_GRACE_MS = 1500L;

        private static boolean inited;
        private static long lastQueryAt;
        private static String pkg;
        private static String cls;
        private static long since;
        private static String pendingPkg;
        private static long pendingAt;

        static Snap snap(Context c) {
            if (c == null) return null;
            synchronized (LOCK) {
                long now = System.currentTimeMillis();
                if (!inited) {
                    inited = true;
                    load(c);
                    long from = lastQueryAt > 0L
                            ? Math.max(now - LOOKBACK_MS, lastQueryAt - OVERLAP_MS)
                            : now - LOOKBACK_MS;
                    fetch(c, from, now);
                    lastQueryAt = now;
                } else if (now > lastQueryAt) {
                    // 60s 重叠：usage 事件可能晚到；重复重放是幂等的。
                    fetch(c, Math.max(0L, lastQueryAt - OVERLAP_MS), now);
                    lastQueryAt = now;
                }
                settle(now);
                save(c);
                if (pkg == null || pkg.isEmpty()) return null;
                return new Snap(pkg, cls, Src.USAGE_RESUMED, since, -1, 0,
                        false, false, true, null, null, false, false, false);
            }
        }

        private static void fetch(Context c, long from, long to) {
            if (to <= from) return;
            try {
                android.app.usage.UsageStatsManager us =
                        (android.app.usage.UsageStatsManager) c.getSystemService("usagestats");
                if (us == null) return;
                android.app.usage.UsageEvents events = us.queryEvents(from, to);
                if (events == null) return;
                android.app.usage.UsageEvents.Event e = new android.app.usage.UsageEvents.Event();
                int n = 0;
                while (events.hasNextEvent()) {
                    if (!events.getNextEvent(e)) break;
                    n++;
                    apply(e.getTimeStamp(), e.getEventType(),
                            e.getPackageName(), e.getClassName());
                }
                if (n > 0) Dbg.i("eyecare-usage", "events=" + n + " from=" + from + " to=" + to);
            } catch (Throwable t) {
                Dbg.w("eyecare-usage", "query " + t);
            }
        }

        private static void load(Context c) {
            try {
                android.content.SharedPreferences sp =
                        c.getSharedPreferences("eyecare", Context.MODE_PRIVATE);
                long q = sp.getLong("usage_query_at", 0L);
                if (q <= 0L || System.currentTimeMillis() - q > LOOKBACK_MS) return;
                lastQueryAt = q;
                pkg = sp.getString("usage_pkg", null);
                cls = sp.getString("usage_cls", null);
                since = sp.getLong("usage_since", 0L);
                pendingPkg = sp.getString("usage_pending", null);
                pendingAt = sp.getLong("usage_pending_at", 0L);
                if (pkg != null && pkg.isEmpty()) pkg = null;
                if (pkg == null) {
                    cls = null;
                    since = 0L;
                }
                Dbg.i("eyecare-usage", "load pkg=" + pkg + " q=" + q
                        + " pending=" + pendingPkg);
            } catch (Throwable t) {
                Dbg.w("eyecare-usage", "load " + t);
            }
        }

        private static void save(Context c) {
            try {
                android.content.SharedPreferences sp =
                        c.getSharedPreferences("eyecare", Context.MODE_PRIVATE);
                sp.edit()
                        .putLong("usage_query_at", lastQueryAt)
                        .putString("usage_pkg", pkg)
                        .putString("usage_cls", cls)
                        .putLong("usage_since", since)
                        .putString("usage_pending", pendingPkg)
                        .putLong("usage_pending_at", pendingAt)
                        .apply();
            } catch (Throwable t) {
                Dbg.w("eyecare-usage", "save " + t);
            }
        }

        private static void apply(long ts, int type, String p, String cl) {
            if (p == null || p.isEmpty()) return;

            if (type == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED) {
                if (plausible(p)) {
                    if (!p.equals(pkg)) {
                        Dbg.i("eyecare-usage", "resume " + p + " was=" + pkg + " ts=" + ts);
                        pkg = p;
                        cls = cl;
                        since = ts;
                    } else {
                        // 同应用换页/换 Activity：不重置 since，不当作切换。
                        cls = cl;
                        Dbg.i("eyecare-usage", "same " + p + " cls=" + cl);
                    }
                    pendingPkg = null;
                    pendingAt = 0L;
                    return;
                }
                if (imeLike(p)) {
                    // 输入法弹出/收起不是前台切换。
                    return;
                }
                if (launcherLike(p)) {
                    if (pkg != null) Dbg.i("eyecare-usage", "launcher " + p + " was=" + pkg);
                    pkg = null;
                    cls = null;
                    since = 0L;
                    pendingPkg = null;
                    pendingAt = 0L;
                }
                // 其他系统窗口（通知栏/权限框/安装器）不改变底层应用，忽略。
                return;
            }

            if (type == android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED
                    || type == android.app.usage.UsageEvents.Event.ACTIVITY_STOPPED) {
                if (pkg != null && pkg.equals(p)) {
                    pendingPkg = p;
                    pendingAt = ts;
                    Dbg.i("eyecare-usage", "pending " + p + " stop="
                            + (type == android.app.usage.UsageEvents.Event.ACTIVITY_STOPPED)
                            + " ts=" + ts);
                }
            }
        }

        private static void settle(long now) {
            if (pendingPkg == null) return;
            if (!pendingPkg.equals(pkg)) {
                pendingPkg = null;
                pendingAt = 0L;
                return;
            }
            if (now - pendingAt <= PAUSE_GRACE_MS) return;
            Dbg.i("eyecare-usage", "clear " + pkg + " pause=" + (now - pendingAt) + "ms");
            pkg = null;
            cls = null;
            since = 0L;
            pendingPkg = null;
            pendingAt = 0L;
        }
    }

    /** 这个包名能不能当"用户正在用的应用"：桌面/系统 UI/输入法/安装器都不算 */
    static boolean plausiblePkg(String p) {
        return plausible(p);
    }

    /** 桌面（含隐私桌面/平行空间的 launcher）：它是窗口，但不是用户正在用的应用。 */
    static boolean launcherLike(String p) {
        if (p == null) return false;
        String l = p.toLowerCase(java.util.Locale.ROOT);
        return l.contains("launcher") || l.endsWith(".home");
    }

    static boolean plausible(String p) {
        return p != null && !p.isEmpty() && !shellLike(p) && !imeLike(p);
    }

    /** 输入法：它们一弹窗就会顶掉前台应用，但它不是用户在用的应用 */
    private static boolean imeLike(String p) {
        if (p == null) return true;
        String l = p.toLowerCase(java.util.Locale.ROOT);
        return l.contains("inputmethod") || l.endsWith(".ime") || l.contains("keyboard")
                || l.contains("sogou.input") || l.contains("iflytek") || l.contains("baidu.input")
                || l.contains("touchpal") || l.contains("google.android.inputmethod");
    }

    /** 桌面 / 系统 UI / 安装器不算"用户正在用的应用" */
    private static boolean shellLike(String p) {
        if (p == null) return true;
        String l = p.toLowerCase(java.util.Locale.ROOT);
        return launcherLike(p) || l.contains("systemui")
                || l.contains("packageinstaller") || l.contains("permissioncontroller")
                || l.contains("multiwindow") || l.contains("smartmulti")
                || l.contains("notification") || l.contains("toast");
    }

    static boolean a11yAlive() {
        return A11yService.isAlive();
    }
}
/** 杂项 */
class Util {
    private static final SimpleDateFormat SDF = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
    private static final SimpleDateFormat HM = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private static final SimpleDateFormat FMT = new SimpleDateFormat("今天 HH:mm:ss", Locale.CHINA);
    private static final SimpleDateFormat MD = new SimpleDateFormat("M月d日", Locale.CHINA);

    static String hms(long ts) { return SDF.format(new Date(ts)); }

    /** 人话时间：06:14（主卡「下次」用，秒数交给倒计时） */
    static String hm(long ts) { return HM.format(new Date(ts)); }

    /** 秒数→人话：30 秒 / 5 分钟 / 1 分 30 秒 / 2 小时 / 2 小时 5 分 */
    static String durBrief(int s) {
        if (s < 60) return s + " 秒";
        int h = s / 3600, m = (s % 3600) / 60, r = s % 60;
        if (h > 0) {
            String base = h + " 小时";
            if (m > 0) base += " " + m + " 分";
            if (r > 0) base += " " + r + " 秒";
            return base;
        }
        return r == 0 ? m + " 分钟" : m + " 分 " + r + " 秒";
    }

    /** 秒数→表盘式：45 / 5:03 / 1:05:03（单位由旁边的标签给出） */
    static String durClock(int s) {
        if (s < 60) return String.valueOf(s);
        int h = s / 3600, m = (s % 3600) / 60, r = s % 60;
        if (h > 0) return h + ":" + (m < 10 ? "0" + m : String.valueOf(m))
                + ":" + (r < 10 ? "0" + r : String.valueOf(r));
        return m + ":" + (r < 10 ? "0" + r : String.valueOf(r));
    }

    /** 当前数值该用哪个单位：0 秒 / 1 分 / 2 时 */
    static int durTier(int s) {
        return s < 60 ? 0 : (s < 3600 ? 1 : 2);
    }
    static String today(long ts) { return FMT.format(new Date(ts)); }

    /** 当天 0 点 */
    static long dayStart(long ts) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** 分组标签：今天 / 昨天 / 8月12日 */
    static String md(long ts) {
        return MD.format(new Date(ts));
    }

    static String dayLabel(long ts) {
        long diff = Math.round((dayStart(System.currentTimeMillis()) - dayStart(ts)) / 86400000.0);
        if (diff <= 0) return "今天";
        if (diff == 1) return "昨天";
        return MD.format(new Date(ts));
    }

    /**
     * 免打扰匹配：同一份应用的分身、双开、平行空间，包名会多出后缀
     * （com.x.y.clone / .parallel / com.x.y2 …）。选了主包，在分身里用也该算命中。
     */
    static boolean sameApp(String picked, String fg) {
        if (picked == null || fg == null) return false;
        if (picked.equals(fg)) return true;
        String p = picked.toLowerCase(Locale.ROOT);
        String l = fg.toLowerCase(Locale.ROOT);
        if (!l.startsWith(p + ".")) return false;
        String tail = l.substring(p.length() + 1);
        return tail.contains("clone") || tail.contains("parallel") || tail.contains("dual")
                || tail.contains("multi") || tail.contains("space") || tail.matches("\\d{1,2}");
    }

    private static final java.util.HashMap<String, String> APP_LABELS = new java.util.HashMap<>();

    static String appLabel(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "未识别应用";
        String cached = APP_LABELS.get(pkg);
        if (cached != null) return cached;
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            String label = pm.getApplicationLabel(ai).toString();
            if (!label.isEmpty()) {
                APP_LABELS.put(pkg, label);
                return label;
            }
        } catch (Throwable t) {
        }
        return pkg;
    }

    /** 人性化的"下一次"时刻：今天 19:36 / 明天 08:00 / 11月16日 08:00 */
    static String upcoming(long ts) {
        if (ts <= 0) return "--:--";
        java.util.Calendar now = java.util.Calendar.getInstance();
        java.util.Calendar t = java.util.Calendar.getInstance();
        t.setTimeInMillis(ts);
        boolean sameYear = t.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR);
        boolean sameDay = sameYear
                && t.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR);
        if (sameDay) return new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(ts));
        now.add(java.util.Calendar.DAY_OF_YEAR, 1);
        if (sameYear
                && t.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)) {
            return "明天 " + new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(ts));
        }
        return new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(new Date(ts));
    }

    /** 剩余时间文案：还有 4 分 32 秒 / 已到期 */
    static String remain(long at) {
        long ms = at - System.currentTimeMillis();
        if (ms <= 0) return "即将提醒";
        long s = ms / 1000;
        return "还有 " + durBrief((int) Math.min(Integer.MAX_VALUE, s));
    }
}

/**
 * 提醒页背景图仓库：多张图放在 files/bg/ 下，文件名就是排序依据。
 * 升级时会把老版本的单张 breakbg.jpg 迁进来，保证已导入的图不失效。
 */
class BgStore {
    static final String DIR = "bg";
    static final String LEGACY = "breakbg.jpg";
    static java.io.File dir(Context c) {
        java.io.File d = new java.io.File(c.getFilesDir(), DIR);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 2.5.2~2.5.4 把内置默认背景落到过 bg/ 下，升级后清掉，别混进用户图片列表 */
    static void purgeDefaultImages(Context c) {
        try {
            java.io.File[] fs = dir(c).listFiles();
            if (fs == null) return;
            for (java.io.File f : fs) {
                String n = f.getName();
                if (n.startsWith("bg_default") && n.endsWith(".jpg")) f.delete();
            }
        } catch (Throwable ignored) { }
    }

    /** 永久撤销条只在当前进程有效；冷启动时把上次残留的待撤销文件清掉，避免占空间。 */
    static void purgeTrash(Context c) {
        try {
            java.io.File[] fs = dir(c).listFiles();
            if (fs == null) return;
            for (java.io.File f : fs) {
                if (f.getName().toLowerCase().startsWith("trash_")) f.delete();
            }
        } catch (Throwable ignored) { }
    }

    /** 老版本单图 → 多图目录（只做一次，幂等） */
    static void migrate(Context c) {
        try {
            java.io.File old = new java.io.File(c.getFilesDir(), LEGACY);
            if (!old.exists()) return;
            java.io.File dst = new java.io.File(dir(c), "bg_legacy.jpg");
            if (!dst.exists()) old.renameTo(dst);
            else old.delete();
            Config cfg = Config.load(c, null);
            if (cfg.bgCurrent == null || cfg.bgCurrent.isEmpty()) {
                Settings.put(c, "bgCurrent", dst.getName(), "breakBg", "img");
            }
        } catch (Throwable ignored) { }
    }

    static java.util.List<java.io.File> list(Context c) {
        java.util.List<java.io.File> out = new java.util.ArrayList<>();
        java.io.File[] fs = dir(c).listFiles();
        if (fs == null) return out;
        for (java.io.File f : fs) {
            String n = f.getName().toLowerCase();
            if (!n.endsWith(".jpg")) continue;
            if (n.startsWith("breakbg_preview") || n.startsWith("swap_tmp")
                    || n.startsWith("trash_")) continue;   // trash_ = 待撤销删除
            out.add(f);
        }
        java.util.Collections.sort(out, new java.util.Comparator<java.io.File>() {
            @Override public int compare(java.io.File a, java.io.File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    /**
     * 读源图的 EXIF 方向（1~8 的标准值）。读不到按 1（正常）处理 ——
     * 云盘/截屏类 provider 的图经常没有 EXIF，不能当成异常。
     */
    private static int exifOrientation(java.io.File f) {
        try {
            android.media.ExifInterface ex = new android.media.ExifInterface(f.getAbsolutePath());
            return ex.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL);
        } catch (Throwable t) {
            return android.media.ExifInterface.ORIENTATION_NORMAL;
        }
    }

    /**
     * 按 EXIF 方向把像素摆正。
     * BitmapFactory 只解像素、不认方向标签，而 compress 也不会把方向写回去，
     * 所以不在这里转正的话，侧拍/竖拍的照片是「永久歪着存进来」的。
     */
    private static android.graphics.Bitmap upright(android.graphics.Bitmap b, int o) {
        if (b == null || o <= android.media.ExifInterface.ORIENTATION_NORMAL) return b;
        android.graphics.Matrix m = new android.graphics.Matrix();
        switch (o) {
            case android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.setScale(-1, 1); break;
            case android.media.ExifInterface.ORIENTATION_ROTATE_180: m.setRotate(180); break;
            case android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL: m.setScale(1, -1); break;
            case android.media.ExifInterface.ORIENTATION_TRANSPOSE:
                m.setRotate(90); m.postScale(-1, 1); break;
            case android.media.ExifInterface.ORIENTATION_ROTATE_90: m.setRotate(90); break;
            case android.media.ExifInterface.ORIENTATION_TRANSVERSE:
                m.setRotate(270); m.postScale(-1, 1); break;
            case android.media.ExifInterface.ORIENTATION_ROTATE_270: m.setRotate(270); break;
            default: return b;
        }
        try {
            android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(
                    b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            if (out != b) {
                b.recycle();
                return out;
            }
        } catch (Throwable ignored) { }
        return b;
    }

    /**
     * 存原图副本：先落地成临时文件再解码（最长边压到 2400 以内，够用且不至于太占空间）。
     * 落临时文件有两个理由：一是不少云盘/相册 provider 的流第二次 open 会失败或很慢，
     * 二是 ExifInterface 读方向、以及「探尺寸 + 正式解码」两次解码都只有文件读得动。
     */
    static boolean saveOriginal(android.content.Context c, android.net.Uri uri, java.io.File target) {
        java.io.File raw = null;
        try {
            raw = new java.io.File(c.getCacheDir(),
                    "bg_import_" + System.nanoTime() + ".tmp");
            java.io.InputStream in = c.getContentResolver().openInputStream(uri);
            if (in == null) return false;
            java.io.FileOutputStream fo = new java.io.FileOutputStream(raw);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
            fo.close();
            in.close();
            if (raw.length() == 0) return false;

            android.graphics.BitmapFactory.Options probe = new android.graphics.BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(raw.getAbsolutePath(), probe);
            if (probe.outWidth <= 0 || probe.outHeight <= 0) return false;   // 解不了的格式（如老系统上的 HEIC）

            int sample = 1;
            int longSide = Math.max(probe.outWidth, probe.outHeight);
            while (longSide / (sample * 2) >= 2400) sample *= 2;

            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            android.graphics.Bitmap bmp =
                    android.graphics.BitmapFactory.decodeFile(raw.getAbsolutePath(), o);
            if (bmp == null) return false;
            bmp = upright(bmp, exifOrientation(raw));   // 先摆正，再按摆正后的边长缩放

            // 仍然超标就再等比缩一次，避免超大图占空间
            int w = bmp.getWidth(), h = bmp.getHeight();
            int maxSide = Math.max(w, h);
            if (maxSide > 2400) {
                float s = 2400f / maxSide;
                android.graphics.Bitmap scaled = android.graphics.Bitmap.createScaledBitmap(
                        bmp, Math.round(w * s), Math.round(h * s), true);
                if (scaled != bmp) {
                    bmp.recycle();
                    bmp = scaled;
                }
            }

            java.io.FileOutputStream fos = new java.io.FileOutputStream(target);
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, fos);
            fos.close();
            bmp.recycle();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (raw != null) {
                try { raw.delete(); } catch (Throwable ignored) { }
            }
        }
    }

    /** 本次该用哪张；顺序模式会推进游标 */
    static java.io.File pick(Context c, Config cfg) {
        java.util.List<java.io.File> fs = list(c);
        if (fs.isEmpty()) return null;
        String auto = cfg.bgAuto == null ? "" : cfg.bgAuto;
        if ("random".equals(auto)) {
            return fs.get(new java.util.Random().nextInt(fs.size()));
        }
        if ("seq".equals(auto)) {
            int idx = Math.abs(cfg.bgIndex) % fs.size();
            java.io.File f = fs.get(idx);
            Settings.put(c, "bgIndex", (idx + 1) % fs.size());
            return f;
        }
        String cur = cfg.bgCurrent;
        if (cur != null && !cur.isEmpty()) {
            for (java.io.File f : fs) if (f.getName().equals(cur)) return f;
        }
        return fs.get(0);
    }
}

/** 把原图按用户选的填充方式合成成一张屏幕尺寸的背景 */
class BgRender {

    /**
     * 模糊底：缩小到 1/16 → 三次 box blur → 压暗 35% → 降饱和到 0.85 → 放大回原尺寸。
     * 放大这一步本身就带插值平滑，所以最终是一张柔和的同色底，不会出现色块边界。
     */
    /**
     * 把原图按 fit/center 摆到屏幕尺寸的透明画布上，并把上下边缘做成羽化（alpha 渐隐）。
     * 叠在模糊底上时，清晰图边缘会自然融进模糊底，不会出现一条直的硬分界。
     */
    static android.graphics.Bitmap feathered(android.graphics.Bitmap src, int scrW, int scrH, boolean centerOnly) {
        try {
            android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(
                    scrW, scrH, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(out);
            int w, h;
            if (centerOnly) {
                w = src.getWidth();
                h = src.getHeight();
                if (w > scrW || h > scrH) {
                    float s = Math.min(scrW / (float) w, scrH / (float) h);
                    w = Math.round(w * s);
                    h = Math.round(h * s);
                }
            } else {
                float s = Math.min(scrW / (float) src.getWidth(), scrH / (float) src.getHeight());
                w = Math.round(src.getWidth() * s);
                h = Math.round(src.getHeight() * s);
            }
            int x = (scrW - w) / 2;
            int y = (scrH - h) / 2;
            android.graphics.Paint p = new android.graphics.Paint(
                    android.graphics.Paint.FILTER_BITMAP_FLAG | android.graphics.Paint.DITHER_FLAG);
            cv.drawBitmap(src, null, new android.graphics.Rect(x, y, x + w, y + h), p);
            featherEdge(out, y, y + h, 48);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 让图片上下边缘各 48px 渐变透明 */
    private static void featherEdge(android.graphics.Bitmap b, int top, int bottom, int feather) {
        int w = b.getWidth();
        int h = b.getHeight();
        int f = Math.max(1, Math.min(feather, (bottom - top) / 3));
        int[] row = new int[w];
        for (int i = 0; i < f; i++) {
            float k = (i + 1) / (float) f;
            int yy = top + i;
            if (yy >= 0 && yy < h) {
                b.getPixels(row, 0, w, 0, yy, w, 1);
                for (int j = 0; j < w; j++) row[j] = ((int) ((row[j] >>> 24) * k) << 24) | (row[j] & 0x00FFFFFF);
                b.setPixels(row, 0, w, 0, yy, w, 1);
            }
            int yb = bottom - 1 - i;
            if (yb >= 0 && yb < h) {
                b.getPixels(row, 0, w, 0, yb, w, 1);
                for (int j = 0; j < w; j++) row[j] = ((int) ((row[j] >>> 24) * k) << 24) | (row[j] & 0x00FFFFFF);
                b.setPixels(row, 0, w, 0, yb, w, 1);
            }
        }
    }

    /** 按文件名读原图（降采样到最长边 2400），用于生成羽化层 */
    static android.graphics.Bitmap source(Context c, String name) {
        try {
            if (name == null || name.isEmpty()) return null;
            java.io.File f = new java.io.File(BgStore.dir(c), name);
            if (!f.exists()) return null;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int s = 1;
            while (o.outWidth > 0 && o.outWidth / (s * 2) >= 2400) s *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = s;
            return android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    static android.graphics.Bitmap blurred(android.graphics.Bitmap src) {
        try {
            int sw = Math.max(1, src.getWidth() / 16);
            int sh = Math.max(1, src.getHeight() / 16);
            android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(src, sw, sh, true);
            int[] px = new int[sw * sh];
            small.getPixels(px, 0, sw, 0, 0, sw, sh);
            boxBlur(px, sw, sh, 2);
            boxBlur(px, sw, sh, 2);
            for (int i = 0; i < px.length; i++) {
                int v = px[i];
                int a = (v >>> 24) & 0xFF;
                int r = (v >> 16) & 0xFF, g = (v >> 8) & 0xFF, b = v & 0xFF;
                int lum = (r * 77 + g * 151 + b * 28) >> 8;
                r = clamp255((int) (lum + (r - lum) * 0.85f));
                g = clamp255((int) (lum + (g - lum) * 0.85f));
                b = clamp255((int) (lum + (b - lum) * 0.85f));
                r = (int) (r * 0.80f);
                g = (int) (g * 0.80f);
                b = (int) (b * 0.80f);
                px[i] = (a << 24) | (r << 16) | (g << 8) | b;
            }
            small.setPixels(px, 0, sw, 0, 0, sw, sh);
            return android.graphics.Bitmap.createScaledBitmap(
                    small, src.getWidth(), src.getHeight(), true);
        } catch (Throwable t) {
            return src;
        }
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static void boxBlur(int[] px, int w, int h, int r) {
        int[] tmp = new int[px.length];
        for (int y = 0; y < h; y++) {
            int base = y * w;
            for (int x = 0; x < w; x++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                for (int k = -r; k <= r; k++) {
                    int xx = x + k;
                    if (xx < 0 || xx >= w) continue;
                    int v = px[base + xx];
                    a += (v >>> 24); rr += (v >> 16) & 0xFF; gg += (v >> 8) & 0xFF; bb += v & 0xFF; n++;
                }
                tmp[base + x] = ((a / n) << 24) | ((rr / n) << 16) | ((gg / n) << 8) | (bb / n);
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                for (int k = -r; k <= r; k++) {
                    int yy = y + k;
                    if (yy < 0 || yy >= h) continue;
                    int v = tmp[yy * w + x];
                    a += (v >>> 24); rr += (v >> 16) & 0xFF; gg += (v >> 8) & 0xFF; bb += v & 0xFF; n++;
                }
                px[y * w + x] = ((a / n) << 24) | ((rr / n) << 16) | ((gg / n) << 8) | (bb / n);
            }
        }
    }

    static final String COVER = "cover";
    static final String FIT = "fit";
    static final String STRETCH = "stretch";
    static final String CENTER = "center";

    static android.graphics.Bitmap compose(android.content.Context c, java.io.File src, String fit) {
        return compose(c, src, fit,
                c.getResources().getDisplayMetrics().widthPixels,
                c.getResources().getDisplayMetrics().heightPixels);
    }

    /**
     * 指定目标尺寸的合成：排版编辑器画横屏预览时，按「真实横屏像素」合成再整体缩放，
     * 这样填充方式、留边、裁切都与实机横屏完全一致（用竖屏尺寸合成再拉进横向盒子会变形）。
     */
    static android.graphics.Bitmap compose(android.content.Context c, java.io.File src,
                                           String fit, int tw, int th) {
        if (src == null || !src.exists()) return null;
        if (tw <= 0 || th <= 0) return null;

        android.graphics.Bitmap b;
        try {
            android.graphics.BitmapFactory.Options probe = new android.graphics.BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(src.getAbsolutePath(), probe);
            int sample = 1;
            while (probe.outWidth / (sample * 2) >= tw && probe.outHeight / (sample * 2) >= th) sample *= 2;

            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            b = android.graphics.BitmapFactory.decodeFile(src.getAbsolutePath(), o);
        } catch (Throwable t) {
            return null;
        }
        if (b == null) return null;

        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(tw, th,
                android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas cv = new android.graphics.Canvas(out);
        android.graphics.Paint p = new android.graphics.Paint(
                android.graphics.Paint.FILTER_BITMAP_FLAG | android.graphics.Paint.DITHER_FLAG);

        String mode = fit == null ? COVER : fit;
        int bw = b.getWidth(), bh = b.getHeight();

        if (STRETCH.equals(mode)) {
            // 拉伸：强行填满，比例会变（用户自己选的）
            cv.drawBitmap(b, null, new android.graphics.RectF(0, 0, tw, th), p);
        } else if (FIT.equals(mode) || CENTER.equals(mode)) {
            // 适应 / 居中：完整显示，四周用主色渐变补
            drawBackdrop(cv, tw, th, avgColor(b));
            float sc = CENTER.equals(mode) ? 1f : Math.min(tw / (float) bw, th / (float) bh);
            float dw = bw * sc, dh = bh * sc;
            cv.save();
            cv.translate((tw - dw) / 2f, (th - dh) / 2f);
            cv.scale(sc, sc);
            cv.drawBitmap(b, 0, 0, p);
            cv.restore();
        } else {
            // 填充（默认）：铺满，超出裁掉
            float sc = Math.max(tw / (float) bw, th / (float) bh);
            float dw = bw * sc, dh = bh * sc;
            cv.save();
            cv.translate((tw - dw) / 2f, (th - dh) / 2f);
            cv.scale(sc, sc);
            cv.drawBitmap(b, 0, 0, p);
            cv.restore();
        }
        b.recycle();
        return out;
    }

    private static void drawBackdrop(android.graphics.Canvas cv, int tw, int th, int base) {
        int deep = blendColor(base, 0xFF000000, 0.62f);
        android.graphics.RadialGradient rg = new android.graphics.RadialGradient(
                tw / 2f, th / 2f, Math.max(tw, th) * 0.72f,
                base, deep, android.graphics.Shader.TileMode.CLAMP);
        android.graphics.Paint p = new android.graphics.Paint();
        p.setShader(rg);
        p.setDither(true);
        cv.drawRect(0, 0, tw, th, p);
    }

    static int avgColor(android.graphics.Bitmap b) {
        try {
            android.graphics.Bitmap one = android.graphics.Bitmap.createScaledBitmap(b, 1, 1, true);
            int c = one.getPixel(0, 0);
            one.recycle();
            return c;
        } catch (Throwable t) {
            return 0xFF23232A;
        }
    }

    static int blendColor(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }
}
