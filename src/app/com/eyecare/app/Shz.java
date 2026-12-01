package com.eyecare.app;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shizuku 桥：让本应用借 shell 权限做两件事
 * 1) 拿到 WRITE_SECURE_SETTINGS，让 A11yKeeper 能把无障碍服务"摘挂"回来；
 * 2) 跑 shell 命令（dumpsys 读真实播放态、input keyevent 发媒体键）。
 *
 * 不依赖 root：Shizuku 以 adb/shell（uid 2000）身份运行，授权后本应用拿到同样的能力。
 * 前提：清单里要有 rikka.shizuku.ShizukuProvider（build_orig.py 注入），否则收不到 binder。
 */
class Shz {
    private static final String TAG = "eyecare-shz";
    static final String PERM = "android.permission.WRITE_SECURE_SETTINGS";
    static final int REQ = 0x5B01;

    /** 单条命令的硬超时。dumpsys 正常 100~500ms，10s 已经非常宽裕。 */
    private static final long EXEC_TIMEOUT_MS = 10000L;
    /** 输出上限，只用于防止异常进程把内存打满；正常 dumpsys audio 约 125KB。 */
    private static final int EXEC_MAX_BYTES = 4 * 1024 * 1024;

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static boolean listening;
    private static Runnable pending;

    /** Shizuku 服务是否可用（正在运行且 binder 活着） */
    static boolean available() {
        try {
            return rikka.shizuku.Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    static int version() {
        try {
            return rikka.shizuku.Shizuku.getVersion();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 本应用是否已被 Shizuku 授权 */
    static boolean granted() {
        try {
            return rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 申请授权：Shizuku 会弹自己的确认框 */
    static void request(Activity a, Runnable after) {
        pending = after;
        listen();
        try {
            if (!rikka.shizuku.Shizuku.pingBinder()) {
                Log.i(TAG, "request skip: shizuku 没在运行");
                return;
            }
            if (rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                Log.i(TAG, "request skip: 已经授权");
                runPending();
                return;
            }
            rikka.shizuku.Shizuku.requestPermission(REQ);
            Log.i(TAG, "request sent");
        } catch (Throwable t) {
            Log.w(TAG, "request failed: " + t);
        }
    }

    private static void listen() {
        if (listening) return;
        listening = true;
        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(
                    new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
                        @Override
                        public void onRequestPermissionResult(int requestCode, int grantResult) {
                            Log.i(TAG, "result code=" + requestCode + " grant=" + grantResult);
                            runPending();
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "listen failed: " + t);
        }
    }

    private static void runPending() {
        final Runnable r = pending;
        pending = null;
        if (r == null) return;
        H.post(r);
    }

    /** WRITE_SECURE_SETTINGS 是否已经可用于写系统设置（adb 授权 或 Shizuku 代劳） */
    static boolean canWriteSecure(android.content.Context c) {
        try {
            return c.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 用 Shizuku 的 shell（uid 2000）跑一条命令，返回 [退出码, stdout+stderr]；null 表示跑不了。
     *
     * 与旧实现的三点区别（设计文档 3.7 / P8）：
     *  - 10s 硬超时，超时就 destroy 子进程，返回 -1，绝不无限挂住调用线程；
     *  - stdout/stderr 两个线程并行 drain，避免任一管道写满把子进程卡死；
     *  - 不再在 64KB 处停读并 close：那会让 dumpsys 输出被截断，还会让子进程收到 SIGPIPE。
     *    这里持续 drain 到 EOF，只在累计 4MB 后停止保留内容（仍继续读，防止堵管道）。
     */
    static String[] exec(final String... cmd) {
        moe.shizuku.server.IRemoteProcess p = null;
        InputStream in = null;
        InputStream es = null;
        Thread tOut = null;
        Thread tErr = null;
        final ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        final AtomicBoolean done = new AtomicBoolean(false);
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        try {
            android.os.IBinder b = rikka.shizuku.Shizuku.getBinder();
            if (b == null) return null;
            moe.shizuku.server.IShizukuService svc =
                    moe.shizuku.server.IShizukuService.Stub.asInterface(b);
            p = svc.newProcess(cmd, null, null);
            if (p == null) return null;
            in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(p.getInputStream());
            es = new android.os.ParcelFileDescriptor.AutoCloseInputStream(p.getErrorStream());

            tOut = pump(in, outBuf, EXEC_MAX_BYTES, "eyecare-shz-out");
            tErr = pump(es, errBuf, EXEC_MAX_BYTES, "eyecare-shz-err");
            tOut.start();
            tErr.start();

            final moe.shizuku.server.IRemoteProcess fp = p;
            Thread watchdog = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(EXEC_TIMEOUT_MS);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    if (done.get()) return;
                    timedOut.set(true);
                    try {
                        fp.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            }, "eyecare-shz-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();

            int code;
            try {
                code = p.waitFor();
            } catch (Throwable t) {
                code = -1;
            }
            done.set(true);
            if (timedOut.get()) code = -1;

            join(tOut, 1200L);
            join(tErr, 1200L);
            if (tOut.isAlive()) closeQuietly(in);
            if (tErr.isAlive()) closeQuietly(es);
            join(tOut, 500L);
            join(tErr, 500L);

            String out = new String(outBuf.toByteArray(), "UTF-8");
            String err = new String(errBuf.toByteArray(), "UTF-8");
            if (timedOut.get()) {
                Log.w(TAG, "exec timeout: " + joinCmd(cmd));
            }
            return new String[]{String.valueOf(code), out + err};
        } catch (Throwable t) {
            Log.w(TAG, "exec failed: " + t);
            return null;
        } finally {
            closeQuietly(in);
            closeQuietly(es);
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Thread pump(final InputStream in, final ByteArrayOutputStream buf,
                               final int cap, String name) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] b = new byte[8192];
                try {
                    int n;
                    while ((n = in.read(b)) > 0) {
                        int room = cap - buf.size();
                        if (room > 0) {
                            buf.write(b, 0, Math.min(n, room));
                        }
                        // room <= 0 时继续读但不再保留：不能让子进程阻塞在写满的管道上。
                    }
                } catch (Throwable ignored) {
                } finally {
                    closeQuietly(in);
                }
            }
        }, name);
        t.setDaemon(true);
        return t;
    }

    private static void join(Thread t, long ms) {
        if (t == null) return;
        try {
            t.join(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) return;
        try {
            in.close();
        } catch (Throwable ignored) {
        }
    }

    private static String joinCmd(String[] cmd) {
        if (cmd == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cmd.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(cmd[i]);
        }
        return sb.toString();
    }

    /** 后台线程把 WRITE_SECURE_SETTINGS 授给本应用（走 Shizuku 的 shell 身份） */
    static void grantSecure(final android.content.Context c, final Runnable done) {
        new Thread(new Runnable() {
            @Override public void run() {
                final String[] r = exec("pm", "grant", c.getPackageName(), PERM);
                Log.i(TAG, "grant -> " + (r == null ? "null" : r[0] + " " + r[1].trim()));
                if (done != null) H.post(done);
            }
        }, "eyecare-shz-grant").start();
    }
}
