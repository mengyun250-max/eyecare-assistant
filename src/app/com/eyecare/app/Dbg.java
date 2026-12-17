package com.eyecare.app;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 运行日志：这台 ROM 的 logd 会丢掉本应用的 logcat 输出，所以把同样的行落到
 * /sdcard/Android/data/com.eyecare.app/files/media-debug.txt（无需任何权限）。
 * 超过 256KB 清零一次——只清不复制，不保留旧文件。
 *
 * 崩溃日志：crash.log。由 install() 装的兜底处理器在崩溃时静默写入；
 * 只追加、不轮转、不复制、不设上限（一次崩溃 1KB 上下，轮转只会把同一份写成两份）。
 * 没有设置页入口，需要时直接从 files/ 里取。
 */
public class Dbg {
    private static final Object LOCK = new Object();
    private static final long MAX = 256 * 1024L;
    private static File file;
    private static File crashFile;
    private static File mediaOnly;
    private static boolean installed;
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
    private static final SimpleDateFormat FULL =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    public static void init(Context c) {
        if (file != null || c == null) {
            return;
        }
        File dir = c.getExternalFilesDir(null);
        if (dir == null) {
            return;
        }
        file = new File(dir, "media-debug.txt");
        crashFile = new File(dir, "crash.log");
        mediaOnly = new File(dir, "media-events.txt");
        if (file.length() > MAX) {
            file.delete();
        }
    }

    /**
     * 装进程级兜底：未捕获异常先写 crash.log，再交回系统原来的处理器。
     * 重复调用安全，只装一次；写日志失败也绝不吞掉原异常。
     */
    public static void install(Context c) {
        init(c);
        if (installed) {
            return;
        }
        installed = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable th) {
                try {
                    crash(t, th);
                } catch (Throwable ignored) {
                    // 兜底里不能再抛
                }
                if (prev != null) {
                    prev.uncaughtException(t, th);
                }
            }
        });
    }

    public static void i(String tag, String msg) {
        Log.i(tag, msg);
        write("I", tag, msg);
    }

    public static void w(String tag, String msg) {
        Log.w(tag, msg);
        write("W", tag, msg);
    }

    /** 崩溃只写 crash.log 一处：时间 + 线程 + 完整堆栈，追加，不改名不清空 */
    private static void crash(Thread t, Throwable th) {
        if (crashFile == null) {
            return;
        }
        StringWriter sw = new StringWriter();
        if (th != null) {
            th.printStackTrace(new PrintWriter(sw));
        }
        append(crashFile,
                FULL.format(new Date()) + " crash " + (t == null ? "?" : t.getName())
                        + "\n" + sw + "\n", 0L);
    }

    private static void write(String lvl, String tag, String msg) {
        if (file == null) {
            return;
        }
        synchronized (LOCK) {
            String line = FMT.format(new Date()) + " " + lvl + " " + tag + ": " + msg + "\n";
            append(file, line, MAX);
            // Keep media decisions separate from high-frequency scroll events.
            if ("eyecare-media".equals(tag) && msg != null
                    && (msg.startsWith("TG ") || msg.startsWith("GUARD "))) {
                append(mediaOnly, line, 64 * 1024L);
            }
        }
    }

    /** 日志尾部；供诊断页展示与复制。读不到就返回占位文本。 */
    static String tail(int maxLines) {
        if (file == null) {
            return "(日志未初始化)";
        }
        synchronized (LOCK) {
            java.io.FileInputStream in = null;
            try {
                in = new java.io.FileInputStream(file);
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                String[] lines = out.toString("UTF-8").split("\n");
                int from = Math.max(0, lines.length - maxLines);
                StringBuilder b = new StringBuilder();
                for (int i = from; i < lines.length; i++) {
                    b.append(lines[i]).append('\n');
                }
                return b.length() == 0 ? "(暂无日志)" : b.toString();
            } catch (Throwable t) {
                return "(读取失败)";
            } finally {
                if (in != null) {
                    try { in.close(); } catch (Throwable ignored) { }
                }
            }
        }
    }

    static void clear() {
        if (file == null) {
            return;
        }
        synchronized (LOCK) {
            try { file.delete(); } catch (Throwable ignored) { }
            try { if (mediaOnly != null) mediaOnly.delete(); } catch (Throwable ignored) { }
        }
    }

    /** 日志文件路径（诊断页展示用） */
    static String path() {
        return file == null ? "" : file.getAbsolutePath();
    }

    /** 追加写；max>0 且超限时先清空一次（只清不复制）。任何异常都吞掉，日志不能影响业务 */
    private static void append(File target, String text, long max) {
        if (target == null) {
            return;
        }
        synchronized (LOCK) {
            FileOutputStream out = null;
            try {
                if (max > 0L && target.length() > max) {
                    target.delete();
                }
                out = new FileOutputStream(target, true);
                out.write(text.getBytes("UTF-8"));
                out.flush();
            } catch (Throwable t) {
                // 忽略：日志失败不能影响业务
            } finally {
                if (out != null) {
                    try {
                        out.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }
}
