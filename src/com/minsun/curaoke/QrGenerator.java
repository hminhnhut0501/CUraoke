package com.minsun.curaoke;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.nio.charset.StandardCharsets;

/**
 * Zero-dependency QR Code generator (Byte mode, ECC Level L, auto Version 1..5).
 */
public final class QrGenerator {

    private static final int[] CAP_L = {0, 17, 32, 53, 78, 106};
    private static final int[] TOTAL_CW = {0, 26, 44, 70, 100, 134};
    private static final int[] DATA_CW = {0, 19, 34, 55, 80, 108};
    private static final int[] ECC_CW = {0, 7, 10, 15, 20, 26};
    private static final int[] ALIGN_POS = {0, -1, 18, 22, 26, 30};

    private static final int[] EXP = new int[256];
    private static final int[] LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11d;
        }
        EXP[255] = EXP[0];
    }

    private QrGenerator() { }

    public static Bitmap encode(String text, int sizePx) {
        if (text == null) return null;
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int ver = 1;
        while (ver <= 5 && data.length > CAP_L[ver]) ver++;
        if (ver > 5) return null;

        int n = 17 + ver * 4;
        boolean[][] modules = new boolean[n][n];
        boolean[][] isFunc = new boolean[n][n];

        drawFinder(modules, isFunc, 0, 0);
        drawFinder(modules, isFunc, n - 7, 0);
        drawFinder(modules, isFunc, 0, n - 7);
        for (int i = 8; i < n - 8; i++) {
            setFunc(modules, isFunc, 6, i, i % 2 == 0);
            setFunc(modules, isFunc, i, 6, i % 2 == 0);
        }
        setFunc(modules, isFunc, 8, n - 8, true);
        if (ALIGN_POS[ver] > 0) {
            drawAlignment(modules, isFunc, ALIGN_POS[ver], ALIGN_POS[ver]);
        }
        for (int i = 0; i < 9; i++) {
            if (i != 6) {
                isFunc[i][8] = true;
                isFunc[8][i] = true;
            }
        }
        for (int i = n - 8; i < n; i++) {
            isFunc[i][8] = true;
            isFunc[8][i] = true;
        }

        byte[] codewords = buildCodewords(data, ver);
        placeData(modules, isFunc, n, codewords);

        // Apply mask 0: (x + y) % 2 == 0
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (!isFunc[x][y] && ((x + y) & 1) == 0) {
                    modules[x][y] = !modules[x][y];
                }
            }
        }
        // Format info for ECC=L (01), Mask=0 (000) -> 0x77c4 (15 bits MSB first)
        int fmt = 0x77c4;
        for (int i = 0; i < 15; i++) {
            boolean bit = ((fmt >> (14 - i)) & 1) != 0;
            if (i < 6) modules[8][i] = bit;
            else if (i < 8) modules[8][i + 1] = bit;
            else modules[8][n - 15 + i] = bit;

            if (i < 8) modules[n - 1 - i][8] = bit;
            else if (i == 8) modules[7][8] = bit;
            else modules[14 - i][8] = bit;
        }

        int quiet = 2;
        int total = n + quiet * 2;
        int scale = Math.max(2, sizePx / total);
        int imgSize = total * scale;
        Bitmap bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.RGB_565);
        int[] pixels = new int[imgSize * imgSize];
        java.util.Arrays.fill(pixels, Color.WHITE);
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (!modules[x][y]) continue;
                int px = (x + quiet) * scale;
                int py = (y + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int row = (py + dy) * imgSize + px;
                    for (int dx = 0; dx < scale; dx++) {
                        pixels[row + dx] = Color.BLACK;
                    }
                }
            }
        }
        bmp.setPixels(pixels, 0, imgSize, 0, 0, imgSize, imgSize);
        return bmp;
    }

    private static void setFunc(boolean[][] m, boolean[][] f, int x, int y, boolean v) {
        m[x][y] = v;
        f[x][y] = true;
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int ox, int oy) {
        int n = m.length;
        for (int dy = -1; dy <= 7; dy++) {
            for (int dx = -1; dx <= 7; dx++) {
                int x = ox + dx, y = oy + dy;
                if (x < 0 || y < 0 || x >= n || y >= n) continue;
                int dist = Math.max(Math.abs(dx - 3), Math.abs(dy - 3));
                boolean black = (dx >= 0 && dx <= 6 && dy >= 0 && dy <= 6) && (dist != 2);
                setFunc(m, f, x, y, black);
            }
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] f, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(m, f, cx + dx, cy + dy, dist != 1);
            }
        }
    }

    private static byte[] buildCodewords(byte[] data, int ver) {
        int dataLen = DATA_CW[ver];
        int eccLen = ECC_CW[ver];
        byte[] buf = new byte[TOTAL_CW[ver]];

        int bitPos = 0;
        bitPos = putBits(buf, bitPos, 0b0100, 4); // Byte mode
        bitPos = putBits(buf, bitPos, data.length, 8);
        for (byte b : data) {
            bitPos = putBits(buf, bitPos, b & 0xFF, 8);
        }
        bitPos = putBits(buf, bitPos, 0, Math.min(4, dataLen * 8 - bitPos));
        while ((bitPos & 7) != 0) bitPos++;
        int idx = bitPos / 8;
        boolean alt = true;
        while (idx < dataLen) {
            buf[idx++] = (byte) (alt ? 0xEC : 0x11);
            alt = !alt;
        }

        int[] gen = rsGenerator(eccLen);
        int[] ecc = new int[eccLen];
        for (int i = 0; i < dataLen; i++) {
            int factor = (buf[i] & 0xFF) ^ ecc[0];
            System.arraycopy(ecc, 1, ecc, 0, eccLen - 1);
            ecc[eccLen - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < eccLen; j++) {
                    ecc[j] ^= gfMul(gen[j], factor);
                }
            }
        }
        for (int i = 0; i < eccLen; i++) {
            buf[dataLen + i] = (byte) ecc[i];
        }
        return buf;
    }

    private static int putBits(byte[] buf, int bitPos, int val, int len) {
        for (int i = len - 1; i >= 0; i--) {
            if (((val >> i) & 1) != 0) {
                buf[bitPos >> 3] |= (1 << (7 - (bitPos & 7)));
            }
            bitPos++;
        }
        return bitPos;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return EXP[(LOG[a] + LOG[b]) % 255];
    }

    private static int[] rsGenerator(int deg) {
        int[] res = new int[deg];
        res[deg - 1] = 1;
        int root = 1;
        for (int i = 0; i < deg; i++) {
            for (int j = 0; j < deg; j++) {
                res[j] = gfMul(res[j], root);
                if (j + 1 < deg) res[j] ^= res[j + 1];
            }
            root = gfMul(root, 2);
        }
        return res;
    }

    private static void placeData(boolean[][] m, boolean[][] f, int n, byte[] codewords) {
        int bitIdx = 0;
        int totalBits = codewords.length * 8;
        int dir = -1;
        for (int right = n - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < n; vert++) {
                int y = (dir < 0) ? (n - 1 - vert) : vert;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (!f[x][y] && bitIdx < totalBits) {
                        m[x][y] = ((codewords[bitIdx >> 3] >> (7 - (bitIdx & 7))) & 1) != 0;
                        bitIdx++;
                    }
                }
            }
            dir = -dir;
        }
    }
}
