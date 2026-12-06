package com.eyecare.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * 应用内更新：只读远端 version.json，发现新版本时提示下载，校验 SHA-256 与签名后交给系统安装器。
 *
 * 远端元数据（放在仓库 update/version.json，由 jsDelivr / GitHub raw / gh-proxy 三路兜底）：
 * {
 *   "code": 707, "name": "2.13.301", "size": 353622,
 *   "sha256": "…", "notes": ["…", "…"],
 *   "apk": ["https://cdn.jsdelivr.net/gh/.../update/eye_care_usage_707.apk", "…"]
 * }
 * 校验只信任本应用自己的签名：更新包必须是同一把钥匙签出来的包，系统安装器本身也会再验一次。
 */
final class UpdateChecker {
    private static final String TAG = "eyecare-update";
    private static final String[] META = {
            "https://raw.githubusercontent.com/mengyun250-max/eyecare-assistant/main/update/version.json",
            "https://gh-proxy.com/https://raw.githubusercontent.com/mengyun250-max/eyecare-assistant/main/update/version.json",
            "https://cdn.jsdelivr.net/gh/mengyun250-max/eyecare-assistant@main/update/version.json"
    };
    static final String PREF = "update";
    private static final long DAY = 24L * 60 * 60 * 1000;
    private static final String FILE_PREFIX = "eye_care_usage_";
    private static final String MIME = "application/vnd.android.package-archive";

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static boolean checking;
    private static AlertDialog progressDlg;
    private static long downloadId;
    private static int[] apkIndex = { 0 };
    private static JSONObject pendingMeta;

    private UpdateChecker() { }

    /** 启动时静默检查；manual=true 表示用户主动点“检查更新”，失败/最新都会给反馈。 */
    static void check(final Activity a, final boolean manual) {
        if (checking) return;
        final SharedPreferences p = a.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (!manual && System.currentTimeMillis() - p.getLong("lastCheck", 0) < DAY) return;
        checking = true;
        new Thread(new Runnable() {
            @Override public void run() {
                JSONObject meta = null;
                String err = null;
                for (String base : META) {
                    try {
                        String url = base + (base.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
                        meta = new JSONObject(fetch(url));
                        if (meta.optInt("code", 0) > 0) break;
                        meta = null;
                    } catch (Throwable t) {
                        err = String.valueOf(t.getMessage());
                        meta = null;
                    }
                }
                final JSONObject m = meta;
                final String e = err;
                H.post(new Runnable() {
                    @Override public void run() {
                        checking = false;
                        if (m == null) {
                            if (manual) toast(a, "检查更新失败" + (e == null ? "" : "：" + e));
                            return;
                        }
                        p.edit().putLong("lastCheck", System.currentTimeMillis()).apply();
                        try {
                            int code = m.optInt("code", 0);
                            int cur = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionCode;
                            if (code <= cur) {
                                p.edit().remove("ignored").apply();
                                if (manual) toast(a, "已是最新版本 " + BuildConfigName.of(a));
                                return;
                            }
                            if (!manual && code == p.getInt("ignored", 0)) return;
                            showUpdate(a, m, code, manual);
                        } catch (Throwable t) {
                            if (manual) toast(a, "检查更新失败：" + t.getMessage());
                        }
                    }
                });
            }
        }, "update-check").start();
    }

    private static String fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(6000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "eyecare-update");
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 64 * 1024) throw new IllegalStateException("元数据过大");
            }
            in.close();
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static void showUpdate(final Activity a, final JSONObject m, final int code, final boolean manual) {
        pendingMeta = m;
        apkIndex[0] = 0;
        if (!(a instanceof MainActivity)) return;
        if (manual) {
            ((MainActivity) a).showUpdateDialog(m, code);
        } else {
            ((MainActivity) a).showUpdateBar(m, code);
        }
    }

    static void startDownload(final Activity a, final JSONObject m) {
        final String[] urls = apkUrls(m);
        if (urls.length == 0) {
            toast(a, "更新包地址为空");
            return;
        }
        if (apkIndex[0] >= urls.length) {
            toast(a, "所有下载地址都失败了，请稍后再试");
            return;
        }
        final String url = urls[apkIndex[0]];
        final String fileName = FILE_PREFIX + m.optInt("code", 0) + ".apk";
        try {
            DownloadManager dm = (DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) throw new IllegalStateException("下载服务不可用");
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle("护眼助手更新");
            req.setDescription(m.optString("name", "") + " · 正在下载");
            req.setMimeType(MIME);
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            downloadId = dm.enqueue(req);
            a.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putLong("downloadId", downloadId).apply();
            showProgress(a, m);
        } catch (Throwable t) {
            apkIndex[0]++;
            startDownload(a, m);
        }
    }

    /** 安装完成后静默清掉下载的 APK（只处理本应用的替换广播）。 */
    static void cleanupAfterInstall(final Context c) {
        cleanupNow(c);
        try {
            IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_REPLACED);
            f.addDataScheme("package");
            c.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context ctx, Intent i) {
                    try {
                        Uri d = i.getData();
                        if (d == null || !c.getPackageName().equals(d.getSchemeSpecificPart())) return;
                        cleanupNow(c);
                    } catch (Throwable ignored) { }
                }
            }, f);
        } catch (Throwable ignored) { }
    }

    private static void cleanupNow(Context c) {
        try {
            DownloadManager dm = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return;
            long id = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong("downloadId", 0L);
            if (id != 0L) dm.remove(id);
            DownloadManager.Query q = new DownloadManager.Query()
                    .setFilterByStatus(DownloadManager.STATUS_SUCCESSFUL);
            Cursor cu = dm.query(q);
            if (cu != null) {
                int idc = cu.getColumnIndex(DownloadManager.COLUMN_ID);
                int tc = cu.getColumnIndex(DownloadManager.COLUMN_TITLE);
                while (cu.moveToNext()) {
                    if ("护眼助手更新".equals(cu.getString(tc))) dm.remove(cu.getLong(idc));
                }
                cu.close();
            }
            c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove("downloadId").apply();
        } catch (Throwable ignored) { }
    }

    private static void showProgress(final Activity a, final JSONObject m) {
        pollProgressLite(a, m);
    }

    private static void pollProgressLite(final Activity a, final JSONObject m) {
        H.postDelayed(new Runnable() {
            @Override public void run() {
                DownloadManager dm = (DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm == null) return;
                android.database.Cursor c = null;
                try {
                    c = dm.query(new DownloadManager.Query().setFilterById(downloadId));
                    if (c != null && c.moveToFirst()) {
                        int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        long done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                        long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                        if (status == DownloadManager.STATUS_SUCCESSFUL) {
                            if (a instanceof MainActivity) ((MainActivity) a).hideUpdateProgress();
                            verifyAndInstall(a, m, downloadId);
                            return;
                        }
                        if (status == DownloadManager.STATUS_FAILED) {
                            if (a instanceof MainActivity) ((MainActivity) a).hideUpdateProgress();
                            apkIndex[0]++;
                            startDownload(a, m);
                            return;
                        }
                        int pct = total > 0 ? (int) (done * 100L / total) : -1;
                        if (a instanceof MainActivity) ((MainActivity) a).showUpdateProgress(pct, pct < 0 ? "正在下载…" : "正在下载… " + pct + "%");
                        H.postDelayed(this, 500);
                    } else {
                        H.postDelayed(this, 500);
                    }
                } catch (Throwable ignored) {
                    H.postDelayed(this, 500);
                } finally {
                    if (c != null) c.close();
                }
            }
        }, 500);
    }

    private static void pollProgress(final Activity a, final JSONObject m,
                                     final ProgressBar bar, final TextView msg) {
        H.postDelayed(new Runnable() {
            @Override public void run() {
                if (progressDlg == null && !(a instanceof MainActivity)) return;
                DownloadManager dm = (DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm == null) {
                    progressDlg = null;
                    return;
                }
                android.database.Cursor c = null;
                try {
                    c = dm.query(new DownloadManager.Query().setFilterById(downloadId));
                    if (c != null && c.moveToFirst()) {
                        int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        long done = c.getLong(c.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                        long total = c.getLong(c.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                        if (status == DownloadManager.STATUS_SUCCESSFUL) {
                            if (a instanceof MainActivity) ((MainActivity) a).hideUpdateProgress();
                            dismiss(progressDlg);
                            progressDlg = null;
                            verifyAndInstall(a, m, downloadId);
                            return;
                        }
                        if (status == DownloadManager.STATUS_FAILED) {
                            if (a instanceof MainActivity) ((MainActivity) a).hideUpdateProgress();
                            dismiss(progressDlg);
                            progressDlg = null;
                            apkIndex[0]++;
                            startDownload(a, m);
                            return;
                        }
                        if (total > 0) {
                            int p = (int) (done * 1000L / total);
                            if (a instanceof MainActivity) ((MainActivity) a).showUpdateProgress(p / 10, "正在下载… " + (p / 10) + "%");
                            bar.setIndeterminate(false);
                            bar.setProgress(p);
                            msg.setText("正在下载… " + (p / 10) + "%");
                        } else {
                            if (a instanceof MainActivity) ((MainActivity) a).showUpdateProgress(-1, "正在下载…");
                            msg.setText("正在下载…");
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (c != null) c.close();
                }
                H.postDelayed(this, 500);
            }
        }, 500);
    }

    private static void verifyAndInstall(final Activity a, final JSONObject m, final long id) {
        final String want = m.optString("sha256", "");
        final int code = m.optInt("code", 0);
        toast(a, "正在校验更新包…");
        new Thread(new Runnable() {
            @Override public void run() {
                String error = null;
                try {
                    DownloadManager dm = (DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE);
                    Uri uri = dm == null ? null : dm.getUriForDownloadedFile(id);
                    if (uri == null) throw new IllegalStateException("下载文件不可读");
                    if (want.length() > 0) {
                        MessageDigest md = MessageDigest.getInstance("SHA-256");
                        InputStream in = a.getContentResolver().openInputStream(uri);
                        if (in == null) throw new IllegalStateException("下载文件不可读");
                        try {
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
                        } finally {
                            try { in.close(); } catch (Throwable ignored) { }
                        }
                        if (!want.equalsIgnoreCase(hex(md.digest()))) {
                            throw new IllegalStateException("SHA-256 不一致");
                        }
                    }
                    File cache = new File(a.getCacheDir(), "update-verify.apk");
                    InputStream in = a.getContentResolver().openInputStream(uri);
                    if (in == null) throw new IllegalStateException("下载文件不可读");
                    java.io.FileOutputStream out = new java.io.FileOutputStream(cache);
                    try {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    } finally {
                        try { in.close(); } catch (Throwable ignored) { }
                        try { out.close(); } catch (Throwable ignored) { }
                    }
                    PackageInfo info = a.getPackageManager().getPackageArchiveInfo(
                            cache.getAbsolutePath(), PackageManager.GET_SIGNATURES);
                    if (info == null || !a.getPackageName().equals(info.packageName)) {
                        throw new IllegalStateException("包名不一致");
                    }
                    if (info.versionCode != code) throw new IllegalStateException("版本号不一致");
                    Signature[] sigs = info.signatures;
                    if (sigs == null || sigs.length == 0) throw new IllegalStateException("安装包没有签名");
                    String updateCert = hex(MessageDigest.getInstance("SHA-256")
                            .digest(sigs[0].toByteArray()));
                    PackageInfo self = a.getPackageManager().getPackageInfo(
                            a.getPackageName(), PackageManager.GET_SIGNATURES);
                    String selfCert = hex(MessageDigest.getInstance("SHA-256")
                            .digest(self.signatures[0].toByteArray()));
                    if (!selfCert.equals(updateCert)) throw new IllegalStateException("签名不一致");
                    try { cache.delete(); } catch (Throwable ignored) { }
                } catch (Throwable t) {
                    error = String.valueOf(t.getMessage());
                }
                final String e = error;
                H.post(new Runnable() {
                    @Override public void run() {
                        if (e != null) {
                            toast(a, "校验失败：" + e);
                            return;
                        }
                        install(a, id);
                    }
                });
            }
        }, "update-verify").start();
    }

    private static void install(final Activity a, long id) {
        try {
            if (!a.getPackageManager().canRequestPackageInstalls()) {
                new AlertDialog.Builder(a)
                        .setTitle("允许安装未知应用")
                        .setMessage("更新需要允许本应用安装未知来源应用。")
                        .setPositiveButton("去设置", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                try {
                                    a.startActivity(new Intent(
                                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                            Uri.parse("package:" + a.getPackageName())));
                                } catch (Throwable ignored) { }
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
                return;
            }
            DownloadManager dm = (DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE);
            Uri uri = dm == null ? null : dm.getUriForDownloadedFile(id);
            if (uri == null) {
                toast(a, "安装包不可读，请到下载目录手动安装");
                return;
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, MIME);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (Throwable t) {
            toast(a, "安装失败：" + t.getMessage());
        }
    }

    private static String[] apkUrls(JSONObject m) {
        JSONArray arr = m.optJSONArray("apk");
        if (arr == null || arr.length() == 0) return new String[0];
        String[] out = new String[arr.length()];
        for (int i = 0; i < arr.length(); i++) out[i] = arr.optString(i);
        return out;
    }

    static void cancelDownload(Activity a) {
        try {
            DownloadManager dm = (DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) dm.remove(downloadId);
        } catch (Throwable ignored) { }
        dismiss(progressDlg);
        progressDlg = null;
    }

    private static void dismiss(AlertDialog d) {
        if (d == null) return;
        try { d.dismiss(); } catch (Throwable ignored) { }
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private static boolean dark(Context c) {
        return (c.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private static int title(Context c) { return Color.parseColor(dark(c) ? "#E6E1E9" : "#15161B"); }
    private static int body(Context c) { return Color.parseColor(dark(c) ? "#B9B6C3" : "#4A4B54"); }
    private static int accent(Context c) { return Color.parseColor(dark(c) ? "#AEC6FF" : "#3C5A96"); }
    private static int track(Context c) { return Color.parseColor(dark(c) ? "#3A3945" : "#C9C6D4"); }

    private static int dp(Activity a, float v) {
        return Math.max(1, Math.round(v * a.getResources().getDisplayMetrics().density));
    }

    private static TextView tv(Activity a, String text, float size, int color, boolean bold) {
        TextView v = new TextView(a);
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(color);
        if (bold) v.setTypeface(null, android.graphics.Typeface.BOLD);
        return v;
    }

    private static void toast(Activity a, String s) {
        Toast.makeText(a, s, Toast.LENGTH_SHORT).show();
    }

    /** 只用来把当前版本名显示在“已是最新”提示里。 */
    private static final class BuildConfigName {
        static String of(Activity a) {
            try {
                return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
            } catch (Throwable t) {
                return "";
            }
        }
    }
}
