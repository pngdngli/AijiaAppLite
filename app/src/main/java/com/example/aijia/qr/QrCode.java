package com.example.aijia.qr;

/*
 * QR Code generator algorithm - adapted from Project Nayuki's MIT-licensed Java library.
 * https://www.nayuki.io/page/qr-code-generator-library
 * Simplified to byte-mode encoding only (sufficient for ASCII URLs), ECC level M,
 * versions 1..10, merged into a single dependency-free class.
 *
 * Copyright (c) Project Nayuki. (MIT License)
 * Permission is hereby granted, free of charge, to any person obtaining a copy of
 * this software and associated documentation files (the "Software"), to deal in
 * the Software without restriction, including without limitation the rights to
 * use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies
 * of the Software, and to permit persons to whom the Software is furnished to do so,
 * subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 * The Software is provided "as is", without warranty of any kind.
 */

import java.nio.charset.StandardCharsets;

/**
 * 零依赖二维码生成器：输出 boolean[] 矩阵（true=黑块，无静默区）。
 * byte mode + EC level M + 自动选版本(1..10) + 自动选最佳掩码。
 */
public final class QrCode {
    private QrCode() {}

    private static final int MIN_VERSION = 1;
    private static final int MAX_VERSION = 10;
    private static final int PENALTY_N1 = 3, PENALTY_N2 = 3, PENALTY_N3 = 40, PENALTY_N4 = 10;

    // EC level M (ordinal-based tables reduced to level M)
    private static final int[] ECC_CODEWORDS_PER_BLOCK = { // M, version 0..10
            -1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26
    };
    private static final int[] NUM_ERROR_CORRECTION_BLOCKS = { // M, version 0..10
            -1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5
    };

    /** 入口：把文本编码成 QR 矩阵 */
    public static boolean[] encode(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int version = MIN_VERSION;
        for (; version <= MAX_VERSION; version++) {
            int capacityBits = getNumDataCodewords(version) * 8;
            // byte mode: mode 4bit + charCount 8bit(v<=9)/16bit(v>=10) + data
            int usedBits = 4 + (version <= 9 ? 8 : 16) + data.length * 8;
            if (usedBits <= capacityBits) break;
        }
        if (version > MAX_VERSION) throw new IllegalArgumentException("二维码内容过长");

        // 构造数据位流
        BitBuffer bb = new BitBuffer();
        bb.appendBits(0x4, 4); // byte mode
        bb.appendBits(data.length, version <= 9 ? 8 : 16);
        for (byte b : data) bb.appendBits(b & 0xFF, 8);

        int capacityBits = getNumDataCodewords(version) * 8;
        bb.appendBits(0, Math.min(4, capacityBits - bb.bitLength()));      // 终止符
        bb.appendBits(0, (8 - bb.bitLength() % 8) % 8);                    // 补齐字节
        for (int pad = 0xEC; bb.bitLength() < capacityBits; pad ^= 0xEC ^ 0x11) {
            bb.appendBits(pad, 8);                                          // 交替填充
        }
        byte[] dataCodewords = new byte[bb.bitLength() / 8];
        for (int i = 0; i < bb.bitLength(); i++) {
            dataCodewords[i >>> 3] |= (bb.getBit(i) ? 1 : 0) << (7 - (i & 7));
        }

        int size = version * 4 + 17;
        boolean[][] modules = new boolean[size][size];
        boolean[][] isFunc = new boolean[size][size];

        drawFunctionPatterns(modules, isFunc, size, version);
        byte[] allCodewords = addEccAndInterleave(dataCodewords, version);
        drawCodewords(modules, isFunc, size, allCodewords);

        // 自动选最佳掩码
        int bestMask = 0, minPenalty = Integer.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            applyMask(modules, isFunc, size, i);
            drawFormatBits(modules, isFunc, size, i);
            int p = penaltyScore(modules, size);
            if (p < minPenalty) { minPenalty = p; bestMask = i; }
            applyMask(modules, isFunc, size, i); // XOR 撤销
        }
        applyMask(modules, isFunc, size, bestMask);
        drawFormatBits(modules, isFunc, size, bestMask); // M 级: formatBits=0

        boolean[] out = new boolean[size * size];
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) out[y * size + x] = modules[y][x];
        return out;
    }

    // ---------- 位缓冲 ----------
    private static final class BitBuffer {
        private boolean[] bits = new boolean[64];
        private int len = 0;
        void appendBits(int val, int n) {
            for (int i = n - 1; i >= 0; i--) {
                if (len >= bits.length) bits = java.util.Arrays.copyOf(bits, bits.length * 2);
                bits[len++] = ((val >>> i) & 1) != 0;
            }
        }
        boolean getBit(int i) { return bits[i]; }
        int bitLength() { return len; }
    }

    // ---------- 功能图形 ----------
    private static void drawFunctionPatterns(boolean[][] m, boolean[][] f, int size, int version) {
        for (int i = 0; i < size; i++) {
            setF(m, f, 6, i, i % 2 == 0);
            setF(m, f, i, 6, i % 2 == 0);
        }
        drawFinder(m, f, 3, 3, size);
        drawFinder(m, f, size - 4, 3, size);
        drawFinder(m, f, 3, size - 4, size);
        int[] align = alignmentPositions(version);
        int num = align.length;
        for (int i = 0; i < num; i++) for (int j = 0; j < num; j++) {
            if ((i == 0 && j == 0) || (i == 0 && j == num - 1) || (i == num - 1 && j == 0)) continue;
            drawAlignment(m, f, align[i], align[j]);
        }
        drawFormatBits(m, f, size, 0); // 占位
        // version >= 7 需画版本信息，本项目版本 <= 10，v7-10 需要
        if (version >= 7) drawVersion(m, f, size, version);
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int cx, int cy, int size) {
        for (int dy = -4; dy <= 4; dy++) for (int dx = -4; dx <= 4; dx++) {
            int dist = Math.max(Math.abs(dx), Math.abs(dy));
            int x = cx + dx, y = cy + dy;
            if (x >= 0 && x < size && y >= 0 && y < size) setF(m, f, x, y, dist != 2 && dist != 4);
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] f, int x, int y) {
        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
            setF(m, f, x + dx, y + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
        }
    }

    private static void setF(boolean[][] m, boolean[][] f, int x, int y, boolean dark) {
        m[y][x] = dark;
        f[y][x] = true;
    }

    private static int[] alignmentPositions(int version) {
        if (version == 1) return new int[0];
        int num = version / 7 + 2;
        int step = (version * 8 + num * 3 + 5) / (num * 4 - 4) * 2;
        int[] result = new int[num];
        result[0] = 6;
        for (int i = result.length - 1, pos = version * 4 + 17 - 7; i >= 1; i--, pos -= step) result[i] = pos;
        return result;
    }

    /** EC level M 的 formatBits = 0 */
    private static void drawFormatBits(boolean[][] m, boolean[][] f, int size, int msk) {
        int data = (0 << 3) | msk;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) setF(m, f, 8, i, getBit(bits, i));
        setF(m, f, 8, 7, getBit(bits, 6));
        setF(m, f, 8, 8, getBit(bits, 7));
        setF(m, f, 7, 8, getBit(bits, 8));
        for (int i = 9; i < 15; i++) setF(m, f, 14 - i, 8, getBit(bits, i));
        for (int i = 0; i < 8; i++) setF(m, f, size - 1 - i, 8, getBit(bits, i));
        for (int i = 8; i < 15; i++) setF(m, f, 8, size - 15 + i, getBit(bits, i));
        setF(m, f, 8, size - 8, true);
    }

    private static void drawVersion(boolean[][] m, boolean[][] f, int size, int version) {
        int rem = version;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        int bits = version << 12 | rem;
        for (int i = 0; i < 18; i++) {
            boolean bit = getBit(bits, i);
            int a = size - 11 + i % 3, b = i / 3;
            setF(m, f, a, b, bit);
            setF(m, f, b, a, bit);
        }
    }

    // ---------- 纠错 + 交错 ----------
    private static byte[] addEccAndInterleave(byte[] data, int version) {
        int numBlocks = NUM_ERROR_CORRECTION_BLOCKS[version];
        int blockEccLen = ECC_CODEWORDS_PER_BLOCK[version];
        int rawCodewords = getNumRawDataModules(version) / 8;
        int numShortBlocks = numBlocks - rawCodewords % numBlocks;
        int shortBlockLen = rawCodewords / numBlocks;

        byte[][] blocks = new byte[numBlocks][];
        byte[] rsDiv = rsDivisor(blockEccLen);
        for (int i = 0, k = 0; i < numBlocks; i++) {
            int dataLen = shortBlockLen - blockEccLen + (i < numShortBlocks ? 0 : 1);
            byte[] dat = java.util.Arrays.copyOfRange(data, k, k + dataLen);
            k += dat.length;
            byte[] block = java.util.Arrays.copyOf(dat, shortBlockLen + 1);
            byte[] ecc = rsRemainder(dat, rsDiv);
            System.arraycopy(ecc, 0, block, block.length - blockEccLen, ecc.length);
            blocks[i] = block;
        }
        byte[] result = new byte[rawCodewords];
        for (int i = 0, k = 0; i < blocks[0].length; i++) {
            for (int j = 0; j < blocks.length; j++) {
                if (i != shortBlockLen - blockEccLen || j >= numShortBlocks) result[k++] = blocks[j][i];
            }
        }
        return result;
    }

    private static byte[] rsDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < result.length; j++) {
                result[j] = (byte) rsMul(result[j] & 0xFF, root);
                if (j + 1 < result.length) result[j] ^= result[j + 1];
            }
            root = rsMul(root, 0x02);
        }
        return result;
    }

    private static byte[] rsRemainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ result[0]) & 0xFF;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) result[i] ^= rsMul(divisor[i] & 0xFF, factor);
        }
        return result;
    }

    private static int rsMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z & 0xFF;
    }

    // ---------- 数据放置 ----------
    private static void drawCodewords(boolean[][] m, boolean[][] f, int size, byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!f[y][x] && i < data.length * 8) {
                        m[y][x] = getBit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    // ---------- 掩码 ----------
    private static void applyMask(boolean[][] m, boolean[][] f, int size, int msk) {
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            boolean invert;
            switch (msk) {
                case 0: invert = (x + y) % 2 == 0; break;
                case 1: invert = y % 2 == 0; break;
                case 2: invert = x % 3 == 0; break;
                case 3: invert = (x + y) % 3 == 0; break;
                case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                case 5: invert = x * y % 2 + x * y % 3 == 0; break;
                case 6: invert = (x * y % 2 + x * y % 3) % 2 == 0; break;
                case 7: invert = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                default: invert = false;
            }
            m[y][x] ^= (invert && !f[y][x]);
        }
    }

    // 完整惩罚分（Nayuki 算法）
    private static int penaltyScore(boolean[][] m, int size) {
        int result = 0;
        for (int y = 0; y < size; y++) {
            boolean rc = false; int run = 0; int[] hist = new int[7];
            for (int x = 0; x < size; x++) {
                if (m[y][x] == rc) { run++; if (run == 5) result += PENALTY_N1; else if (run > 5) result++; }
                else { addHistory(run, hist, size); if (!rc) result += countPatterns(hist) * PENALTY_N3; rc = m[y][x]; run = 1; }
            }
            result += terminate(rc, run, hist, size) * PENALTY_N3;
        }
        for (int x = 0; x < size; x++) {
            boolean rc = false; int run = 0; int[] hist = new int[7];
            for (int y = 0; y < size; y++) {
                if (m[y][x] == rc) { run++; if (run == 5) result += PENALTY_N1; else if (run > 5) result++; }
                else { addHistory(run, hist, size); if (!rc) result += countPatterns(hist) * PENALTY_N3; rc = m[y][x]; run = 1; }
            }
            result += terminate(rc, run, hist, size) * PENALTY_N3;
        }
        for (int y = 0; y < size - 1; y++) for (int x = 0; x < size - 1; x++) {
            boolean c = m[y][x];
            if (c == m[y][x+1] && c == m[y+1][x] && c == m[y+1][x+1]) result += PENALTY_N2;
        }
        int dark = 0;
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) if (m[y][x]) dark++;
        int total = size * size;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        result += k * PENALTY_N4;
        return result;
    }

    private static int countPatterns(int[] h) {
        int n = h[1];
        boolean core = n > 0 && h[2] == n && h[3] == n * 3 && h[4] == n && h[5] == n;
        return (core && h[0] >= n * 4 && h[6] >= n ? 1 : 0)
             + (core && h[6] >= n * 4 && h[0] >= n ? 1 : 0);
    }
    private static int terminate(boolean color, int run, int[] h, int size) {
        if (color) { addHistory(run, h, size); run = 0; }
        run += size;
        addHistory(run, h, size);
        return countPatterns(h);
    }
    private static void addHistory(int run, int[] h, int size) {
        if (h[0] == 0) run += size;
        System.arraycopy(h, 0, h, 1, h.length - 1);
        h[0] = run;
    }

    private static boolean getBit(int x, int i) { return ((x >>> i) & 1) != 0; }

    private static int getNumRawDataModules(int ver) {
        int size = ver * 4 + 17;
        int result = size * size;
        result -= 8 * 8 * 3;
        result -= 15 * 2 + 1;
        result -= (size - 16) * 2;
        if (ver >= 2) {
            int numAlign = ver / 7 + 2;
            result -= (numAlign - 1) * (numAlign - 1) * 25;
            result -= (numAlign - 2) * 2 * 20;
            if (ver >= 7) result -= 6 * 3 * 2;
        }
        return result;
    }

    private static int getNumDataCodewords(int ver) {
        return getNumRawDataModules(ver) / 8 - ECC_CODEWORDS_PER_BLOCK[ver] * NUM_ERROR_CORRECTION_BLOCKS[ver];
    }
}
