package com.wajeeh.fmarchive;

import java.io.IOException;
import java.io.InputStream;

/**
 * LZMA decoder core: range decoder, probability models and the sliding dictionary.
 * Written for this project from the public description of the LZMA format. Used by
 * {@link LzmaInputStream} (7z "LZMA") and {@link Lzma2InputStream} (7z and xz "LZMA2").
 */
final class LzmaDecoder {

    private static final int PROB_INIT = 1024;
    private static final int MATCH_MIN = 2;

    // ---- dictionary (circular, grows while it is still filling up, so small files stay small)
    private byte[] dict;
    private final int dictLimit;
    private int dictPos;
    private boolean wrapped;
    private int processedPos;   // counts bytes since the last dictionary reset (only low bits are used)
    private int pendingLen;     // bytes of a match that did not fit into the last call
    private boolean eos;

    // ---- range decoder
    private byte[] rcBuf;
    private int rcPos, rcEnd;
    private InputStream rcIn;
    private int range, code;

    // ---- models
    private int lc, lp, pb;
    private int lpMask, pbMask;
    private short[] literal;
    private final short[] isMatch = new short[12 << 4];
    private final short[] isRep = new short[12];
    private final short[] isRepG0 = new short[12];
    private final short[] isRepG1 = new short[12];
    private final short[] isRepG2 = new short[12];
    private final short[] isRep0Long = new short[12 << 4];
    private final short[] posSlot = new short[4 << 6];
    private final short[] posSpec = new short[114];
    private final short[] align = new short[16];
    private final Len matchLen = new Len();
    private final Len repLen = new Len();
    private int state, rep0, rep1, rep2, rep3;

    private final class Len {
        final short[] choice = new short[2];
        final short[] low = new short[16 << 3];
        final short[] mid = new short[16 << 3];
        final short[] high = new short[256];

        void reset() {
            fill(choice);
            fill(low);
            fill(mid);
            fill(high);
        }

        int decode(int posState) throws IOException {
            if (bit(choice, 0) == 0) return tree(low, posState << 3, 3);
            if (bit(choice, 1) == 0) return 8 + tree(mid, posState << 3, 3);
            return 16 + tree(high, 0, 8);
        }
    }

    LzmaDecoder(int dictSize) {
        if (dictSize < 4096) dictSize = 4096;
        this.dictLimit = dictSize;
        this.dict = new byte[Math.min(dictSize, 1 << 16)];
    }

    // ------------------------------------------------------------------ setup

    /** Sets lc/lp/pb from the one-byte LZMA properties. Returns false when the byte is invalid. */
    boolean setPropsByte(int d) {
        if (d < 0 || d >= 9 * 5 * 5) return false;
        int c = d % 9;
        d /= 9;
        int l = d % 5;
        int p = d / 5;
        setProps(c, l, p);
        return true;
    }

    void setProps(int lc, int lp, int pb) {
        this.lc = lc;
        this.lp = lp;
        this.pb = pb;
        this.lpMask = (1 << lp) - 1;
        this.pbMask = (1 << pb) - 1;
        this.literal = new short[0x300 << (lc + lp)];
        resetState();
    }

    int lc() {
        return lc;
    }

    int lp() {
        return lp;
    }

    void resetState() {
        if (literal != null) fill(literal);
        fill(isMatch);
        fill(isRep);
        fill(isRepG0);
        fill(isRepG1);
        fill(isRepG2);
        fill(isRep0Long);
        fill(posSlot);
        fill(posSpec);
        fill(align);
        matchLen.reset();
        repLen.reset();
        state = 0;
        rep0 = rep1 = rep2 = rep3 = 0;
        pendingLen = 0;
    }

    void resetDict() {
        dictPos = 0;
        wrapped = false;
        processedPos = 0;
        pendingLen = 0;
    }

    private static void fill(short[] a) {
        for (int i = 0; i < a.length; i++) a[i] = PROB_INIT;
    }

    /** Takes the compressed bytes from a stream (7z LZMA). Reads the 5 start bytes. */
    void startStream(InputStream in) throws IOException {
        rcIn = in;
        if (rcBuf == null || rcBuf.length < 1 << 16) rcBuf = new byte[1 << 16];
        rcPos = rcEnd = 0;
        initRange();
    }

    /** Takes the compressed bytes of one LZMA2 chunk from the array. Reads the 5 start bytes. */
    void startChunk(byte[] data, int len) throws IOException {
        rcIn = null;
        rcBuf = data;
        rcPos = 0;
        rcEnd = len;
        initRange();
    }

    private void initRange() throws IOException {
        if (nextByte() != 0) throw new IOException("LZMA data is damaged (bad start byte)");
        code = 0;
        for (int i = 0; i < 4; i++) code = (code << 8) | nextByte();
        range = -1;
        if (code == -1) throw new IOException("LZMA data is damaged (bad start value)");
        eos = false;
    }

    // ------------------------------------------------------------------ range decoder

    private int nextByte() throws IOException {
        if (rcPos >= rcEnd) {
            if (rcIn == null) throw new IOException("LZMA data is cut short");
            int n = rcIn.read(rcBuf, 0, rcBuf.length);
            if (n <= 0) throw new IOException("LZMA data is cut short");
            rcPos = 0;
            rcEnd = n;
        }
        return rcBuf[rcPos++] & 0xFF;
    }

    private int bit(short[] probs, int idx) throws IOException {
        if ((range & 0xFF000000) == 0) {
            range <<= 8;
            code = (code << 8) | nextByte();
        }
        int p = probs[idx];
        int bound = (range >>> 11) * p;
        if ((code ^ 0x80000000) < (bound ^ 0x80000000)) {
            range = bound;
            probs[idx] = (short) (p + ((2048 - p) >>> 5));
            return 0;
        }
        range -= bound;
        code -= bound;
        probs[idx] = (short) (p - (p >>> 5));
        return 1;
    }

    private int tree(short[] probs, int base, int bits) throws IOException {
        int m = 1;
        for (int i = 0; i < bits; i++) m = (m << 1) | bit(probs, base + m);
        return m - (1 << bits);
    }

    private int revTree(short[] probs, int base, int bits) throws IOException {
        int m = 1, sym = 0;
        for (int i = 0; i < bits; i++) {
            int b = bit(probs, base + m);
            m = (m << 1) | b;
            sym |= b << i;
        }
        return sym;
    }

    private int direct(int count) throws IOException {
        int result = 0;
        for (; count > 0; count--) {
            if ((range & 0xFF000000) == 0) {
                range <<= 8;
                code = (code << 8) | nextByte();
            }
            range >>>= 1;
            code -= range;
            int t = code >> 31;
            code += range & t;
            result = (result << 1) + (t + 1);
        }
        return result;
    }

    // ------------------------------------------------------------------ dictionary

    private void prepareWindow() {
        if (dictPos < dict.length) return;
        if (dict.length < dictLimit) {
            int n = (int) Math.min((long) dictLimit, (long) dict.length * 2);
            byte[] nd = new byte[n];
            System.arraycopy(dict, 0, nd, 0, dictPos);
            dict = nd;
        } else {
            dictPos = 0;
            wrapped = true;
        }
    }

    byte[] dict() {
        return dict;
    }

    boolean hasPending() {
        return pendingLen > 0;
    }

    boolean ended() {
        return eos;
    }

    /** Copies bytes of an uncompressed LZMA2 chunk into the dictionary. Returns how many went in (at least 1). */
    int copyUncompressed(InputStream in, int want, int[] outStart) throws IOException {
        prepareWindow();
        int n = Math.min(want, dict.length - dictPos);
        int got = 0;
        while (got < n) {
            int r = in.read(dict, dictPos + got, n - got);
            if (r <= 0) throw new IOException("LZMA2 data is cut short");
            got += r;
        }
        outStart[0] = dictPos;
        dictPos += n;
        processedPos += n;
        pendingLen = 0;
        return n;
    }

    private int getPrev() {
        if (dictPos > 0) return dict[dictPos - 1] & 0xFF;
        return wrapped ? dict[dict.length - 1] & 0xFF : 0;
    }

    private void copyMatch(int limit) {
        int n = Math.min(pendingLen, limit - dictPos);
        int src = dictPos - rep0 - 1;
        if (src < 0) src += dict.length;
        byte[] d = dict;
        int dp = dictPos;
        for (int i = 0; i < n; i++) {
            d[dp++] = d[src++];
            if (src == d.length) src = 0;
        }
        dictPos = dp;
        processedPos += n;
        pendingLen -= n;
    }

    // ------------------------------------------------------------------ decoding

    /**
     * Decodes up to maxOut bytes. The new bytes are in dict()[outStart[0] .. outStart[0]+result).
     * Returns 0 when an end marker was met (or there is nothing more to give).
     */
    int decode(int maxOut, int[] outStart) throws IOException {
        if (literal == null) throw new IOException("LZMA properties are missing");
        prepareWindow();
        int start = dictPos;
        outStart[0] = start;
        int limit = (int) Math.min((long) dict.length, (long) dictPos + maxOut);
        if (pendingLen > 0) copyMatch(limit);
        while (dictPos < limit && !eos) {
            int posState = processedPos & pbMask;
            if (bit(isMatch, (state << 4) + posState) == 0) {
                decodeLiteral();
                continue;
            }
            int len;
            if (bit(isRep, state) == 0) {
                rep3 = rep2;
                rep2 = rep1;
                rep1 = rep0;
                len = matchLen.decode(posState);
                state = state < 7 ? 7 : 10;
                rep0 = decodeDistance(len);
                if (rep0 == -1) {
                    eos = true;
                    break;
                }
            } else {
                if (bit(isRepG0, state) == 0) {
                    if (bit(isRep0Long, (state << 4) + posState) == 0) {
                        checkDistance(rep0);
                        state = state < 7 ? 9 : 11;
                        int src = dictPos - rep0 - 1;
                        if (src < 0) src += dict.length;
                        dict[dictPos++] = dict[src];
                        processedPos++;
                        continue;
                    }
                } else {
                    int dist;
                    if (bit(isRepG1, state) == 0) {
                        dist = rep1;
                    } else {
                        if (bit(isRepG2, state) == 0) {
                            dist = rep2;
                        } else {
                            dist = rep3;
                            rep3 = rep2;
                        }
                        rep2 = rep1;
                    }
                    rep1 = rep0;
                    rep0 = dist;
                }
                len = repLen.decode(posState);
                state = state < 7 ? 8 : 11;
            }
            checkDistance(rep0);
            pendingLen = len + MATCH_MIN;
            copyMatch(limit);
        }
        return dictPos - start;
    }

    private void checkDistance(int dist) throws IOException {
        int avail = wrapped ? dict.length : dictPos;
        if (dist < 0 || dist >= avail) throw new IOException("LZMA data is damaged (bad distance)");
    }

    private void decodeLiteral() throws IOException {
        int prev = getPrev();
        int base = 0x300 * (((processedPos & lpMask) << lc) + (prev >>> (8 - lc)));
        int sym = 1;
        if (state >= 7) {
            checkDistance(rep0);
            int src = dictPos - rep0 - 1;
            if (src < 0) src += dict.length;
            int matchByte = dict[src] & 0xFF;
            do {
                int matchBit = (matchByte >>> 7) & 1;
                matchByte <<= 1;
                int b = bit(literal, base + ((1 + matchBit) << 8) + sym);
                sym = (sym << 1) | b;
                if (matchBit != b) break;
            } while (sym < 0x100);
        }
        while (sym < 0x100) sym = (sym << 1) | bit(literal, base + sym);
        dict[dictPos++] = (byte) sym;
        processedPos++;
        state = state < 4 ? 0 : (state < 10 ? state - 3 : state - 6);
    }

    private int decodeDistance(int len) throws IOException {
        int lenState = len < 4 ? len : 3;
        int slot = tree(posSlot, lenState << 6, 6);
        if (slot < 4) return slot;
        int bits = (slot >>> 1) - 1;
        int dist = (2 | (slot & 1)) << bits;
        if (slot < 14) {
            dist += revTree(posSpec, dist - slot - 1, bits);
        } else {
            dist += direct(bits - 4) << 4;
            dist += revTree(align, 0, 4);
        }
        return dist;
    }
}
