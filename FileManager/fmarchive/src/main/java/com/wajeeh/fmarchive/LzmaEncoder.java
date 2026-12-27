package com.wajeeh.fmarchive;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Packs data with LZMA (the method 7z uses by default). Written for this project from the public LZMA format
 * description: range coder, hash-chain match finder with a short look-ahead, no end marker (7z stores the size).
 * Memory grows with the data, up to about 5 bytes per byte of dictionary.
 */
final class LzmaEncoder {

    private static final int LC = 3, LP = 0, PB = 2;
    private static final int MAX_LEN = 273;
    private static final int LOOK = MAX_LEN + 3;
    private static final int HASH_BITS = 18;
    private static final int CHAIN_DEPTH = 32;
    private static final int NICE_LEN = 64;
    private static final int BLOCK = 1 << 20;

    private final OutputStream out;
    private final int dictSize;
    private long written;       // bytes sent to out

    // ---- range encoder
    private long low;
    private int range = -1;
    private int cache;
    private long cacheSize = 1;
    private final byte[] obuf = new byte[1 << 15];
    private int opos;

    // ---- input window and match finder
    private byte[] buf = new byte[1 << 12];
    private int[] prev = new int[1 << 12];
    private final int[] head = new int[1 << HASH_BITS];
    private final int maxCap;
    private int filled, pos;
    private long absBase;       // position of buf[0] in the whole input

    // ---- models
    private final short[] literal = new short[0x300 << (LC + LP)];
    private final short[] isMatch = new short[12 << 4];
    private final short[] isRep = new short[12];
    private final short[] isRepG0 = new short[12];
    private final short[] isRepG1 = new short[12];
    private final short[] isRepG2 = new short[12];
    private final short[] isRep0Long = new short[12 << 4];
    private final short[] posSlot = new short[4 << 6];
    private final short[] posSpec = new short[114];
    private final short[] align = new short[16];
    private final LenEnc matchLenEnc = new LenEnc();
    private final LenEnc repLenEnc = new LenEnc();
    private int state;
    private final int[] reps = new int[4];

    private int mainLen, mainDist;     // result of findMain

    private static final class LenEnc {
        final short[] choice = new short[2];
        final short[] low = new short[16 << 3];
        final short[] mid = new short[16 << 3];
        final short[] high = new short[256];

        LenEnc() {
            Arrays.fill(choice, (short) 1024);
            Arrays.fill(low, (short) 1024);
            Arrays.fill(mid, (short) 1024);
            Arrays.fill(high, (short) 1024);
        }
    }

    LzmaEncoder(OutputStream out, int dictSize) {
        if (dictSize < 4096) dictSize = 4096;
        this.out = out;
        this.dictSize = dictSize;
        this.maxCap = dictSize + BLOCK;
        Arrays.fill(literal, (short) 1024);
        Arrays.fill(isMatch, (short) 1024);
        Arrays.fill(isRep, (short) 1024);
        Arrays.fill(isRepG0, (short) 1024);
        Arrays.fill(isRepG1, (short) 1024);
        Arrays.fill(isRepG2, (short) 1024);
        Arrays.fill(isRep0Long, (short) 1024);
        Arrays.fill(posSlot, (short) 1024);
        Arrays.fill(posSpec, (short) 1024);
        Arrays.fill(align, (short) 1024);
    }

    /** The 5 property bytes that 7z stores for the coder. */
    byte[] props() {
        byte[] p = new byte[5];
        p[0] = (byte) ((PB * 5 + LP) * 9 + LC);
        for (int i = 0; i < 4; i++) p[1 + i] = (byte) (dictSize >>> (8 * i));
        return p;
    }

    long bytesWritten() {
        return written + opos;
    }

    // ------------------------------------------------------------------ range encoder

    private void put(int b) throws IOException {
        if (opos == obuf.length) {
            out.write(obuf, 0, opos);
            written += opos;
            opos = 0;
        }
        obuf[opos++] = (byte) b;
    }

    private void shiftLow() throws IOException {
        if (low < 0xFF000000L || low > 0xFFFFFFFFL) {
            int carry = (int) (low >>> 32);
            int temp = cache;
            do {
                put(temp + carry);
                temp = 0xFF;
            } while (--cacheSize != 0);
            cache = (int) ((low >>> 24) & 0xFF);
        }
        cacheSize++;
        low = (low & 0x00FFFFFFL) << 8;
    }

    private void bit(short[] probs, int idx, int b) throws IOException {
        int p = probs[idx];
        int bound = (range >>> 11) * p;
        if (b == 0) {
            range = bound;
            probs[idx] = (short) (p + ((2048 - p) >>> 5));
        } else {
            low += bound & 0xFFFFFFFFL;
            range -= bound;
            probs[idx] = (short) (p - (p >>> 5));
        }
        while ((range & 0xFF000000) == 0) {
            range <<= 8;
            shiftLow();
        }
    }

    private void direct(int value, int count) throws IOException {
        for (int i = count - 1; i >= 0; i--) {
            range >>>= 1;
            if (((value >>> i) & 1) != 0) low += range & 0xFFFFFFFFL;
            while ((range & 0xFF000000) == 0) {
                range <<= 8;
                shiftLow();
            }
        }
    }

    private void tree(short[] probs, int base, int bits, int value) throws IOException {
        int m = 1;
        for (int i = bits - 1; i >= 0; i--) {
            int b = (value >>> i) & 1;
            bit(probs, base + m, b);
            m = (m << 1) | b;
        }
    }

    private void revTree(short[] probs, int base, int bits, int value) throws IOException {
        int m = 1;
        for (int i = 0; i < bits; i++) {
            int b = (value >>> i) & 1;
            bit(probs, base + m, b);
            m = (m << 1) | b;
        }
    }

    private void encodeLen(LenEnc e, int len, int posState) throws IOException {
        if (len < 8) {
            bit(e.choice, 0, 0);
            tree(e.low, posState << 3, 3, len);
        } else if (len < 16) {
            bit(e.choice, 0, 1);
            bit(e.choice, 1, 0);
            tree(e.mid, posState << 3, 3, len - 8);
        } else {
            bit(e.choice, 0, 1);
            bit(e.choice, 1, 1);
            tree(e.high, 0, 8, len - 16);
        }
    }

    private void encodeDist(int dist, int len) throws IOException {
        int lenState = len < 4 ? len : 3;
        int slot;
        if (dist < 4) {
            slot = dist;
        } else {
            int n = 31 - Integer.numberOfLeadingZeros(dist);
            slot = (n << 1) | ((dist >>> (n - 1)) & 1);
        }
        tree(posSlot, lenState << 6, 6, slot);
        if (slot >= 4) {
            int bits = (slot >>> 1) - 1;
            int base = (2 | (slot & 1)) << bits;
            int reduced = dist - base;
            if (slot < 14) {
                revTree(posSpec, base - slot - 1, bits, reduced);
            } else {
                direct(reduced >>> 4, bits - 4);
                revTree(align, 0, 4, reduced & 15);
            }
        }
    }

    // ------------------------------------------------------------------ input

    void write(byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            if (filled == buf.length) {
                if (buf.length < maxCap) {
                    int n = Math.min(maxCap, buf.length * 2);
                    buf = Arrays.copyOf(buf, n);
                    prev = Arrays.copyOf(prev, n);
                } else {
                    encode(false);
                    slide();
                }
            }
            int n = Math.min(len, buf.length - filled);
            System.arraycopy(b, off, buf, filled, n);
            filled += n;
            off += n;
            len -= n;
        }
    }

    /** Called when the window is full and everything but the last LOOK bytes is encoded. */
    private void slide() {
        int keep = Math.min(pos, dictSize);
        int delta = pos - keep;
        if (delta <= 0) return;
        System.arraycopy(buf, delta, buf, 0, filled - delta);
        System.arraycopy(prev, delta, prev, 0, filled - delta);
        filled -= delta;
        pos -= delta;
        absBase += delta;
        for (int i = 0; i < head.length; i++) {
            int v = head[i];
            head[i] = v > delta ? v - delta : 0;
        }
        for (int i = 0; i < filled; i++) {
            int v = prev[i];
            prev[i] = v > delta ? v - delta : 0;
        }
    }

    /** Encodes the rest and flushes the range coder. The output stream is not closed. */
    void finish() throws IOException {
        encode(true);
        for (int i = 0; i < 5; i++) shiftLow();
        if (opos > 0) {
            out.write(obuf, 0, opos);
            written += opos;
            opos = 0;
        }
    }

    // ------------------------------------------------------------------ match finder

    private int hash(int p) {
        int v = (buf[p] & 0xFF) | ((buf[p + 1] & 0xFF) << 8) | ((buf[p + 2] & 0xFF) << 16);
        return (v * 0x9E3779B1) >>> (32 - HASH_BITS);
    }

    private void insert(int p) {
        if (p + 2 >= filled) return;
        int h = hash(p);
        prev[p] = head[h];
        head[h] = p + 1;
    }

    private int commonLen(int a, int b, int max) {
        int n = 0;
        while (n < max && buf[a + n] == buf[b + n]) n++;
        return n;
    }

    /** Finds the longest earlier match for position p. Sets mainLen (0 if none) and mainDist (zero based). */
    private void findMain(int p) {
        mainLen = 0;
        mainDist = 0;
        int avail = Math.min(filled - p, MAX_LEN);
        if (avail < 3) return;
        int cand = head[hash(p)] - 1;
        int depth = CHAIN_DEPTH;
        while (cand >= 0 && depth-- > 0) {
            int dist = p - cand - 1;
            if (dist >= dictSize) break;
            if (buf[cand + mainLen] == buf[p + mainLen] || mainLen == 0) {
                int len = commonLen(cand, p, avail);
                if (len > mainLen) {
                    mainLen = len;
                    mainDist = dist;
                    if (len >= NICE_LEN || len == avail) break;
                }
            }
            cand = prev[cand] - 1;
        }
        if (mainLen < 3) mainLen = 0;
        else if (mainLen == 3 && mainDist >= (1 << 14)) mainLen = 0;
    }

    // ------------------------------------------------------------------ parsing

    private void encode(boolean eof) throws IOException {
        while (pos < filled) {
            if (!eof && filled - pos < LOOK) break;
            encodeOne();
        }
    }

    private void encodeOne() throws IOException {
        int avail = Math.min(filled - pos, MAX_LEN);
        int repLen = 0, repIdx = 0;
        for (int i = 0; i < 4; i++) {
            int d = reps[i];
            if (d + 1 > pos || d >= dictSize) continue;
            int len = commonLen(pos - d - 1, pos, avail);
            if (len > repLen) {
                repLen = len;
                repIdx = i;
            }
        }
        findMain(pos);
        int ml = mainLen, md = mainDist;

        int kind;   // 0 literal, 1 match, 2 rep, 3 short rep
        if (repLen >= 2 && repLen >= NICE_LEN) {
            kind = 2;
        } else if (ml >= NICE_LEN) {
            kind = 1;
        } else if (repLen >= 2 && (repLen + 1 >= ml || (repLen + 2 >= ml && md >= 512) || (repLen + 3 >= ml && md >= 32768))) {
            kind = 2;
        } else if (ml >= 3) {
            kind = 1;
            if (avail > 4 && ml < 32) {
                findMain(pos + 1);
                if (mainLen > ml || (mainLen == ml && mainDist < md >> 2)) kind = 0;
            }
        } else if (reps[0] + 1 <= pos && buf[pos - reps[0] - 1] == buf[pos]) {
            kind = 3;
        } else {
            kind = 0;
        }

        int posState = (int) ((absBase + pos) & ((1 << PB) - 1));
        int len;
        switch (kind) {
            case 1:
                len = ml;
                bit(isMatch, (state << 4) + posState, 1);
                bit(isRep, state, 0);
                encodeLen(matchLenEnc, len - 2, posState);
                encodeDist(md, len - 2);
                reps[3] = reps[2];
                reps[2] = reps[1];
                reps[1] = reps[0];
                reps[0] = md;
                state = state < 7 ? 7 : 10;
                break;
            case 2:
                len = repLen;
                bit(isMatch, (state << 4) + posState, 1);
                bit(isRep, state, 1);
                if (repIdx == 0) {
                    bit(isRepG0, state, 0);
                    bit(isRep0Long, (state << 4) + posState, 1);
                } else {
                    bit(isRepG0, state, 1);
                    if (repIdx == 1) {
                        bit(isRepG1, state, 0);
                    } else {
                        bit(isRepG1, state, 1);
                        bit(isRepG2, state, repIdx - 2);
                    }
                    int d = reps[repIdx];
                    for (int i = repIdx; i > 0; i--) reps[i] = reps[i - 1];
                    reps[0] = d;
                }
                encodeLen(repLenEnc, len - 2, posState);
                state = state < 7 ? 8 : 11;
                break;
            case 3:
                len = 1;
                bit(isMatch, (state << 4) + posState, 1);
                bit(isRep, state, 1);
                bit(isRepG0, state, 0);
                bit(isRep0Long, (state << 4) + posState, 0);
                state = state < 7 ? 9 : 11;
                break;
            default:
                len = 1;
                encodeLiteral(posState);
                break;
        }
        for (int i = 0; i < len; i++) insert(pos + i);
        pos += len;
    }

    private void encodeLiteral(int posState) throws IOException {
        bit(isMatch, (state << 4) + posState, 0);
        int prevByte = pos > 0 ? buf[pos - 1] & 0xFF : 0;
        int base = 0x300 * ((int) (((absBase + pos) & ((1 << LP) - 1)) << LC) + (prevByte >>> (8 - LC)));
        int cur = buf[pos] & 0xFF;
        int m = 1;
        if (state >= 7) {
            int matchByte = buf[pos - reps[0] - 1] & 0xFF;
            boolean matching = true;
            for (int i = 7; i >= 0; i--) {
                int b = (cur >>> i) & 1;
                if (matching) {
                    int mb = (matchByte >>> i) & 1;
                    bit(literal, base + ((1 + mb) << 8) + m, b);
                    matching = mb == b;
                } else {
                    bit(literal, base + m, b);
                }
                m = (m << 1) | b;
            }
        } else {
            for (int i = 7; i >= 0; i--) {
                int b = (cur >>> i) & 1;
                bit(literal, base + m, b);
                m = (m << 1) | b;
            }
        }
        state = state < 4 ? 0 : (state < 10 ? state - 3 : state - 6);
    }
}
