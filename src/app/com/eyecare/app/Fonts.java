package com.eyecare.app;

import android.content.Context;
import android.graphics.Typeface;

import java.io.File;
import java.util.HashMap;

/**
 * 字体：只留一个系统字体 + 用户自己下载/导入的字体文件。
 *
 * id 规则：
 *   ""                 系统字体（默认）
 *   "file:xxx.ttf"     files/fonts 下的字体（下载或导入）
 *
 * 旧版本存过 condensed / light / serif / mono / plain 这几个家族 id，
 * 这里一律当系统字体处理 —— 内置字库已经去掉，不能让老配置渲染成别的样子或崩掉。
 */
class Fonts {
    private static final HashMap<String, Typeface> CACHE = new HashMap<>();

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "fonts");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static boolean has(Context c, String id) {
        if (id == null || !id.startsWith("file:")) return false;
        return new File(dir(c), id.substring(5)).exists();
    }

    static boolean isFileId(String id) {
        return id != null && id.startsWith("file:");
    }

    static Typeface get(Context c, String id) {
        // 非 file: 的 id（含旧版内置家族名）统一走系统字体，缓存键也只留一个
        String key = isFileId(id) ? id : "";
        Typeface t = CACHE.get(key);
        if (t != null) return t;
        try {
            if (key.isEmpty()) {
                t = Typeface.create("sans-serif", Typeface.NORMAL);
            } else {
                File f = new File(dir(c), key.substring(5));
                if (f.exists()) t = Typeface.createFromFile(f);
            }
        } catch (Throwable ignored) {
            t = null;
        }
        if (t == null) t = Typeface.SANS_SERIF;
        CACHE.put(key, t);
        return t;
    }

    static void forget(String id) {
        CACHE.remove(isFileId(id) ? id : "");
    }

    /** 下载进度回调：pct = 0..100，-1 表示服务端没给总大小 */
    interface Progress { void onProgress(int pct); }

    /**
     * 删掉一个字体文件。返回 true 表示列表里已经看不到它了。
     * 有些 ROM 上字体被内存映射时 delete() 会失败：这时改名成 .del 藏起来，
     * 下次进字体页 sweep() 再补删 —— 绝不留一条删不掉的条目。
     */
    static boolean remove(Context c, String fileName) {
        forget("file:" + fileName);
        File f = new File(dir(c), fileName);
        if (!f.exists()) return true;
        if (f.delete()) return true;
        File hide = new File(dir(c), fileName + ".del");
        try { if (hide.exists()) hide.delete(); } catch (Throwable ignored) { }
        if (f.renameTo(hide)) return true;
        return !f.exists();
    }

    /** 清掉 remove() 藏起来的 .del 残留 */
    static void sweep(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.getName().endsWith(".del")) {
                try { f.delete(); } catch (Throwable ignored) { }
            }
        }
    }
}
