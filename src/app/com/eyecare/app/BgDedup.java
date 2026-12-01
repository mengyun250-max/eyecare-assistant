package com.eyecare.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.util.List;

/**
 * 背景图内容查重：64 位 dHash（9×8 灰度差值），汉明距离 ≤ 5 视为同一张。
 * 只比较"解码摆正后的内容"，换格式/重压缩/轻微缩放都能命中；
 * 裁剪、加字这类真实改动会被当作新图。
 */
final class BgDedup {
    private static final int THRESHOLD = 5;
    /** 现有背景图的哈希缓存：文件名 + 大小 + mtime（拖动排序会改名，所以不能按名写死）。 */
    private static final java.util.HashMap<String, Long> CACHE = new java.util.HashMap<String, Long>();

    private BgDedup() { }

    /** 返回与 candidate 内容重复的已存背景序号（从 1 起），没有返回 -1。 */
    static int findDuplicate(List<File> existing, File candidate) {
        long h = compute(candidate);
        if (h == -1L) return -1;
        for (int i = 0; i < existing.size(); i++) {
            long eh = cachedHash(existing.get(i));
            if (eh != -1L && Long.bitCount(h ^ eh) <= THRESHOLD) return i + 1;
        }
        return -1;
    }

    /** 预热缓存：导入页打开时在后台把现有图算一遍，点"应用"时不卡主线程。 */
    static void warm(List<File> existing) {
        for (int i = 0; i < existing.size(); i++) cachedHash(existing.get(i));
    }

    private static long cachedHash(File f) {
        if (f == null || !f.isFile()) return -1L;
        String key = f.getName() + '|' + f.length() + '|' + f.lastModified();
        synchronized (CACHE) {
            Long v = CACHE.get(key);
            if (v != null) return v;
        }
        long h = compute(f);
        if (h != -1L) {
            synchronized (CACHE) { CACHE.put(key, h); }
        }
        return h;
    }

    private static long compute(File f) {
        Bitmap src = null;
        Bitmap small = null;
        try {
            if (f == null || !f.isFile() || f.length() <= 0) return -1L;
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), probe);
            if (probe.outWidth <= 0 || probe.outHeight <= 0) return -1L;
            int sample = 1;
            while (probe.outWidth / (sample * 2) >= 9 && probe.outHeight / (sample * 2) >= 8) {
                sample *= 2;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            src = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (src == null) return -1L;
            small = Bitmap.createScaledBitmap(src, 9, 8, true);
            if (small != src) {
                src.recycle();
                src = null;
            }
            int[] px = new int[72];
            small.getPixels(px, 0, 9, 0, 0, 9, 8);
            int[] lum = new int[72];
            for (int i = 0; i < 72; i++) {
                int c = px[i];
                lum[i] = (((c >> 16) & 0xff) * 299 + ((c >> 8) & 0xff) * 587 + (c & 0xff) * 114) / 1000;
            }
            long h = 0;
            int bit = 0;
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    if (lum[y * 9 + x] > lum[y * 9 + x + 1]) h |= (1L << bit);
                    bit++;
                }
            }
            return h;
        } catch (Throwable t) {
            return -1L;
        } finally {
            if (src != null && !src.isRecycled()) src.recycle();
            if (small != null && small != src && !small.isRecycled()) small.recycle();
        }
    }
}
