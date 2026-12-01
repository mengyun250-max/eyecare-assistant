package com.eyecare.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.util.List;

/**
 * 背景图内容查重：两级 dHash。
 * 先看 64 位粗哈希（9×8 灰度差值，汉明距离 ≤ 5），再用 256 位细哈希
 * （17×16 灰度差值，汉明距离 ≤ 3）复核；两级都命中才算同一张。
 * 这样换格式/重压缩/轻微缩放仍能命中，而"同版式、只差文字"的截图
 * （如两张金额不同的银行回单）不会被误判成重复。
 */
final class BgDedup {
    private static final int THRESHOLD = 5;
    private static final int FINE_THRESHOLD = 3;
    /**
     * 现有背景图的哈希缓存：[0]=64 位粗哈希，[1..4]=256 位细哈希。
     * key 用文件名 + 大小 + mtime（拖动排序会改名，所以不能按名写死）。
     */
    private static final java.util.HashMap<String, long[]> CACHE = new java.util.HashMap<String, long[]>();

    private BgDedup() { }

    /** 返回与 candidate 内容重复的已存背景序号（从 1 起），没有返回 -1。 */
    static int findDuplicate(List<File> existing, File candidate) {
        long[] h = compute(candidate);
        if (h == null) return -1;
        for (int i = 0; i < existing.size(); i++) {
            long[] eh = cachedHash(existing.get(i));
            if (eh != null && same(h, eh)) return i + 1;
        }
        return -1;
    }

    /** 预热缓存：导入页打开时在后台把现有图算一遍，点"应用"时不卡主线程。 */
    static void warm(List<File> existing) {
        for (int i = 0; i < existing.size(); i++) cachedHash(existing.get(i));
    }

    private static boolean same(long[] a, long[] b) {
        if (Long.bitCount(a[0] ^ b[0]) > THRESHOLD) return false;
        int d = 0;
        for (int k = 1; k < 5; k++) {
            d += Long.bitCount(a[k] ^ b[k]);
            if (d > FINE_THRESHOLD) return false;
        }
        return true;
    }

    private static long[] cachedHash(File f) {
        if (f == null || !f.isFile()) return null;
        String key = f.getName() + '|' + f.length() + '|' + f.lastModified();
        synchronized (CACHE) {
            long[] v = CACHE.get(key);
            if (v != null) return v;
        }
        long[] h = compute(f);
        if (h != null) {
            synchronized (CACHE) { CACHE.put(key, h); }
        }
        return h;
    }

    private static long[] compute(File f) {
        Bitmap src = null;
        Bitmap small = null;
        Bitmap fine = null;
        try {
            if (f == null || !f.isFile() || f.length() <= 0) return null;
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), probe);
            if (probe.outWidth <= 0 || probe.outHeight <= 0) return null;
            int sample = 1;
            while (probe.outWidth / (sample * 2) >= 17 && probe.outHeight / (sample * 2) >= 16) {
                sample *= 2;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            src = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (src == null) return null;
            long out = 0;
            small = Bitmap.createScaledBitmap(src, 9, 8, true);
            int[] px = new int[72];
            small.getPixels(px, 0, 9, 0, 0, 9, 8);
            int[] lum = new int[72];
            for (int i = 0; i < 72; i++) {
                int c = px[i];
                lum[i] = (((c >> 16) & 0xff) * 299 + ((c >> 8) & 0xff) * 587 + (c & 0xff) * 114) / 1000;
            }
            int bit = 0;
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    if (lum[y * 9 + x] > lum[y * 9 + x + 1]) out |= (1L << bit);
                    bit++;
                }
            }
            long[] res = new long[5];
            res[0] = out;
            fine = Bitmap.createScaledBitmap(src, 17, 16, true);
            int[] fpx = new int[272];
            fine.getPixels(fpx, 0, 17, 0, 0, 17, 16);
            int[] flum = new int[272];
            for (int i = 0; i < 272; i++) {
                int c = fpx[i];
                flum[i] = (((c >> 16) & 0xff) * 299 + ((c >> 8) & 0xff) * 587 + (c & 0xff) * 114) / 1000;
            }
            int fbit = 0;
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    if (flum[y * 17 + x] > flum[y * 17 + x + 1]) {
                        int k = 1 + (fbit >> 6);
                        res[k] |= (1L << (fbit & 63));
                    }
                    fbit++;
                }
            }
            return res;
        } catch (Throwable t) {
            return null;
        } finally {
            if (src != null && !src.isRecycled()) src.recycle();
            if (small != null && !small.isRecycled()) small.recycle();
            if (fine != null && !fine.isRecycled()) fine.recycle();
        }
    }
}
