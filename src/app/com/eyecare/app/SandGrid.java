package com.eyecare.app;

import java.util.Arrays;

/**
 * 像素沙漏的落沙元胞自动机。
 *
 * 算法移植自开源项目 pixel-hourglass
 * （npm: @sooperdoopersoftware/pixel-hourglass，MIT License）。
 * 每一格只有四种状态：空 / 沙 / 玻璃壁 / 瓶外。
 * 沙粒按重力方向的 8 邻域下落，先直落再滑坡，堆积自然形成锥形与漏斗，
 * 不需要任何粒子物理或碰撞检测。
 */
class SandGrid {

    static final byte EMPTY = 0;
    static final byte SAND = 1;
    static final byte WALL = 2;
    static final byte OUTSIDE = 3;

    /** 8 个方向，索引 0 = 正下方，顺时针每 45° 一格。 */
    private static final int[][] OCT = {
            {0, 1}, {1, 1}, {1, 0}, {1, -1},
            {0, -1}, {-1, -1}, {-1, 0}, {-1, 1}
    };

    final int w, h, neckY;
    final byte[] cells;
    final byte[] shades;

    private final byte[] moved;
    private final byte[] pending;
    private boolean sweepRight = false;
    private int rnd = 0x1F123BB5;

    int totalSand = 0;

    SandGrid(int w, int h, int wallT, int neckHalf, int bulbHalf, int capRows) {
        this.w = w;
        this.h = h;
        this.neckY = h / 2;
        this.cells = new byte[w * h];
        this.shades = new byte[w * h];
        this.moved = new byte[w * h];
        this.pending = new byte[w];
        build(wallT, neckHalf, bulbHalf, capRows);
    }

    private int idx(int x, int y) {
        return y * w + x;
    }

    /** xorshift，比 Math.random() 快得多，且不抢锁。 */
    private float rand01() {
        rnd ^= rnd << 13;
        rnd ^= rnd >>> 17;
        rnd ^= rnd << 5;
        return (rnd & 0x7FFFFFFF) / 2147483648f;
    }

    private float halfWidthAt(int y, int neckHalf, int bulbHalf, int capRows) {
        float maxDist = h / 2f;
        float distFromNeck = Math.abs(y - neckY);
        float t = Math.min(1f, distFromNeck / maxDist);
        float hw = neckHalf + (bulbHalf - neckHalf) * (float) Math.pow(t, 1.5);

        int distFromTop = y;
        int distFromBottom = h - 1 - y;
        if (distFromTop < capRows) {
            float ct = distFromTop / (float) capRows;
            hw *= (float) Math.sqrt(Math.max(0f, 1f - (1f - ct) * (1f - ct)));
        }
        if (distFromBottom < capRows) {
            float ct = distFromBottom / (float) capRows;
            hw *= (float) Math.sqrt(Math.max(0f, 1f - (1f - ct) * (1f - ct)));
        }
        return hw;
    }

    private void build(int wallT, int neckHalf, int bulbHalf, int capRows) {
        float centerX = (w - 1) / 2f;

        // 先按外轮廓向内缩一个壁厚挖出空腔
        Arrays.fill(cells, OUTSIDE);
        for (int y = wallT; y < h - wallT; y++) {
            float rawHw = halfWidthAt(y, neckHalf, bulbHalf, capRows);
            int innerHw = Math.max(1, Math.round(rawHw) - wallT);
            for (int x = 0; x < w; x++) {
                if (Math.abs(x - centerX) <= innerHw) cells[idx(x, y)] = EMPTY;
            }
        }

        // 再从空腔向外长出壁，保证轮廓闭合（顶部/底部圆盖处行宽变化大，不能按行推）
        int reachSq = Math.max(2, wallT * wallT);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (cells[idx(x, y)] != OUTSIDE) continue;
                search:
                for (int dy = -wallT; dy <= wallT; dy++) {
                    for (int dx = -wallT; dx <= wallT; dx++) {
                        if (dx * dx + dy * dy > reachSq) continue;
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || nx >= w || ny < 0 || ny >= h) continue;
                        if (cells[idx(nx, ny)] == EMPTY) {
                            cells[idx(x, y)] = WALL;
                            break search;
                        }
                    }
                }
            }
        }
    }

    /** 把上瓶填到占其高度的 fraction（0-1）。 */
    void fillTop(float fraction) {
        int fillFrom = Math.round(neckY * (1f - fraction));
        if (fillFrom < 0) fillFrom = 0;
        totalSand = 0;
        for (int y = fillFrom; y < neckY; y++) {
            for (int x = 0; x < w; x++) {
                int i = idx(x, y);
                if (cells[i] == EMPTY) {
                    cells[i] = SAND;
                    shades[i] = (byte) (rnd & 0xFF);
                    totalSand++;
                }
            }
        }
    }

    /** 上瓶颈口以上的沙粒数。 */
    int countAbove() {
        int n = 0;
        int end = neckY * w;
        for (int i = 0; i < end; i++) if (cells[i] == SAND) n++;
        return n;
    }

    int countAll() {
        int n = 0;
        for (int i = 0; i < cells.length; i++) if (cells[i] == SAND) n++;
        return n;
    }

    private boolean tryMove(int i, int x, int y, int dir) {
        int nx = x + OCT[dir][0];
        int ny = y + OCT[dir][1];
        if (nx < 0 || nx >= w || ny < 0 || ny >= h) return false;
        int ni = idx(nx, ny);
        if (cells[ni] != EMPTY) return false;
        cells[ni] = SAND;
        shades[ni] = shades[i];
        cells[i] = EMPTY;
        moved[ni] = 1;
        return true;
    }

    /** 推进一步。angleRad = 0 表示重力正下方。 */
    void step(float angleRad) {
        float oct = octantsForAngle(angleRad);
        int lower = (int) Math.floor(oct);
        float upperWeight = oct - lower;

        Arrays.fill(moved, (byte) 0);

        int[] scan = OCT[Math.round(oct) % 8];
        int yStart = scan[1] >= 0 ? h - 1 : 0;
        int yEnd = scan[1] >= 0 ? -1 : h;
        int yStep = scan[1] >= 0 ? -1 : 1;

        sweepRight = !sweepRight;
        boolean rtl = scan[0] != 0 ? scan[0] > 0 : sweepRight;
        int xStart = rtl ? w - 1 : 0;
        int xEnd = rtl ? -1 : w;
        int xStep = rtl ? -1 : 1;

        for (int y = yStart; y != yEnd; y += yStep) {
            // 每行两趟：先让所有沙粒尝试直落，再处理斜滑。
            // 单趟会让缝隙从两侧扩大、中间留丘；两趟才能让缝隙从中心往上升，
            // 沙面像真沙漏那样凹下去。
            Arrays.fill(pending, (byte) -1);
            for (int x = xStart; x != xEnd; x += xStep) {
                int i = idx(x, y);
                if (cells[i] != SAND || moved[i] != 0) continue;
                int o = (rand01() < upperWeight ? lower + 1 : lower) & 7;
                if (!tryMove(i, x, y, o)) pending[x] = (byte) o;
            }
            for (int x = xStart; x != xEnd; x += xStep) {
                int o = pending[x];
                if (o < 0) continue;
                int i = idx(x, y);
                if (cells[i] != SAND) continue;
                int first = rand01() < 0.5f ? 1 : 7;
                if (tryMove(i, x, y, (o + first) & 7)) continue;
                tryMove(i, x, y, (o + 8 - first) & 7);
            }
        }
    }

    private static float octantsForAngle(float rad) {
        float twopi = (float) (Math.PI * 2);
        float n = rad % twopi;
        if (n < 0) n += twopi;
        return (n / (float) (Math.PI / 4)) % 8f;
    }

    /** 把整只沙漏上下颠倒（视觉翻转用）。 */
    void mirror() {
        byte[] nc = new byte[cells.length];
        byte[] ns = new byte[cells.length];
        for (int y = 0; y < h; y++) {
            int src = (h - 1 - y) * w;
            int dst = y * w;
            System.arraycopy(cells, src, nc, dst, w);
            System.arraycopy(shades, src, ns, dst, w);
        }
        System.arraycopy(nc, 0, cells, 0, cells.length);
        System.arraycopy(ns, 0, shades, 0, shades.length);
        Arrays.fill(moved, (byte) 0);
        Arrays.fill(pending, (byte) -1);
    }

    /** 把当前状态写成 ARGB 像素，供 Bitmap 直接上传。 */
    void paintInto(int[] out, int wallColor, int[] sandLut) {
        for (int i = 0; i < cells.length; i++) {
            byte c = cells[i];
            if (c == WALL) out[i] = wallColor;
            else if (c == SAND) out[i] = sandLut[shades[i] & 0xFF];
            else out[i] = 0;
        }
    }
}
