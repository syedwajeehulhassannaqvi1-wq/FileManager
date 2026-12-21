package com.wajeeh.fmarchive;

import java.io.IOException;
import java.io.InputStream;

/**
 * Undoes the "branch converter" filters that make program code compress better (x86, ARM, ARM Thumb,
 * PowerPC, SPARC). Used by 7z and xz. Reading side only.
 */
public final class BcjInputStream extends InputStream {

    public static final int X86 = 1, ARM = 2, ARMT = 3, PPC = 4, SPARC = 5;

    private final InputStream in;
    private final int type;
    private final byte[] buf = new byte[1 << 16];
    private int pos;        // next byte to give out
    private int conv;       // end of the converted part
    private int end;        // end of the data in buf
    private long ip;        // position of buf[0] in the stream
    private boolean eof;
    private int x86State;

    public BcjInputStream(InputStream in, int type) {
        this.in = in;
        this.type = type;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n <= 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        while (pos == conv) {
            if (eof && conv == end) return -1;
            fill();
        }
        int n = Math.min(len, conv - pos);
        System.arraycopy(buf, pos, b, off, n);
        pos += n;
        return n;
    }

    private void fill() throws IOException {
        // move the not yet given bytes to the front
        int keep = end - pos;
        if (pos > 0) {
            System.arraycopy(buf, pos, buf, 0, keep);
            ip += pos;
            pos = 0;
            conv = 0;
            end = keep;
        }
        while (!eof && end < buf.length) {
            int r = in.read(buf, end, buf.length - end);
            if (r < 0) {
                eof = true;
            } else if (r > 0) {
                end += r;
                if (end - conv >= 64) break;
            }
        }
        int done = convert(buf, conv, end - conv, ip + conv);
        conv += done;
        if (eof) conv = end;   // the last few bytes cannot hold a whole instruction: leave them as they are
    }

    /** Converts data[off..off+len) in place and returns how many bytes are final. */
    private int convert(byte[] d, int off, int len, long ipos) {
        switch (type) {
            case X86:
                return x86(d, off, len, (int) ipos);
            case ARM: {
                int i = 0;
                for (; i + 4 <= len; i += 4) {
                    if ((d[off + i + 3] & 0xFF) == 0xEB) {
                        int src = ((d[off + i + 2] & 0xFF) << 16) | ((d[off + i + 1] & 0xFF) << 8) | (d[off + i] & 0xFF);
                        src <<= 2;
                        int dest = src - ((int) ipos + i + 8);
                        dest >>>= 2;
                        d[off + i + 2] = (byte) (dest >>> 16);
                        d[off + i + 1] = (byte) (dest >>> 8);
                        d[off + i] = (byte) dest;
                    }
                }
                return i;
            }
            case ARMT: {
                int i = 0;
                for (; i + 4 <= len; i += 2) {
                    if ((d[off + i + 1] & 0xF8) == 0xF0 && (d[off + i + 3] & 0xF8) == 0xF8) {
                        int src = ((d[off + i + 1] & 7) << 19) | ((d[off + i] & 0xFF) << 11)
                                | ((d[off + i + 3] & 7) << 8) | (d[off + i + 2] & 0xFF);
                        src <<= 1;
                        int dest = src - ((int) ipos + i + 4);
                        dest >>>= 1;
                        d[off + i + 1] = (byte) (0xF0 | ((dest >>> 19) & 7));
                        d[off + i] = (byte) (dest >>> 11);
                        d[off + i + 3] = (byte) (0xF8 | ((dest >>> 8) & 7));
                        d[off + i + 2] = (byte) dest;
                        i += 2;
                    }
                }
                return i;
            }
            case PPC: {
                int i = 0;
                for (; i + 4 <= len; i += 4) {
                    if (((d[off + i] & 0xFF) >>> 2) == 0x12 && (d[off + i + 3] & 3) == 1) {
                        int src = ((d[off + i] & 3) << 24) | ((d[off + i + 1] & 0xFF) << 16)
                                | ((d[off + i + 2] & 0xFF) << 8) | (d[off + i + 3] & 0xFC);
                        int dest = src - ((int) ipos + i);
                        d[off + i] = (byte) (0x48 | ((dest >>> 24) & 3));
                        d[off + i + 1] = (byte) (dest >>> 16);
                        d[off + i + 2] = (byte) (dest >>> 8);
                        d[off + i + 3] = (byte) ((d[off + i + 3] & 3) | (dest & 0xFC));
                    }
                }
                return i;
            }
            case SPARC: {
                int i = 0;
                for (; i + 4 <= len; i += 4) {
                    int b0 = d[off + i] & 0xFF, b1 = d[off + i + 1] & 0xFF;
                    if ((b0 == 0x40 && (b1 & 0xC0) == 0x00) || (b0 == 0x7F && (b1 & 0xC0) == 0xC0)) {
                        int src = (b0 << 24) | (b1 << 16) | ((d[off + i + 2] & 0xFF) << 8) | (d[off + i + 3] & 0xFF);
                        src <<= 2;
                        int dest = src - ((int) ipos + i);
                        dest >>>= 2;
                        dest = (((0 - ((dest >>> 22) & 1)) << 22) & 0x3FFFFFFF) | (dest & 0x3FFFFF) | 0x40000000;
                        d[off + i] = (byte) (dest >>> 24);
                        d[off + i + 1] = (byte) (dest >>> 16);
                        d[off + i + 2] = (byte) (dest >>> 8);
                        d[off + i + 3] = (byte) dest;
                    }
                }
                return i;
            }
            default:
                return len;
        }
    }

    private static final boolean[] MASK_ALLOWED = {true, true, true, false, true, false, false, false};
    private static final int[] MASK_BIT = {0, 1, 2, 2, 3, 3, 3, 3};

    private static boolean ms(int b) {
        return b == 0 || b == 0xFF;
    }

    private int x86(byte[] d, int off, int size, int ip0) {
        if (size < 5) return 0;
        int prevMask = x86State & 7;
        int ip = ip0 + 5;
        int bufferPos = 0;
        int prevPos = -1;
        int limit = size - 4;
        while (true) {
            int p = bufferPos;
            while (p < limit && (d[off + p] & 0xFE) != 0xE8) p++;
            bufferPos = p;
            if (p >= limit) break;
            prevPos = bufferPos - prevPos;
            if (prevPos > 3) {
                prevMask = 0;
            } else {
                prevMask = (prevMask << (prevPos - 1)) & 7;
                if (prevMask != 0) {
                    int b = d[off + p + 4 - MASK_BIT[prevMask]] & 0xFF;
                    if (!MASK_ALLOWED[prevMask] || ms(b)) {
                        prevPos = bufferPos;
                        prevMask = ((prevMask << 1) & 7) | 1;
                        bufferPos++;
                        continue;
                    }
                }
            }
            prevPos = bufferPos;
            if (ms(d[off + p + 4] & 0xFF)) {
                int src = ((d[off + p + 4] & 0xFF) << 24) | ((d[off + p + 3] & 0xFF) << 16)
                        | ((d[off + p + 2] & 0xFF) << 8) | (d[off + p + 1] & 0xFF);
                int dest;
                while (true) {
                    dest = src - (ip + bufferPos);
                    if (prevMask == 0) break;
                    int index = MASK_BIT[prevMask] * 8;
                    int b = (dest >>> (24 - index)) & 0xFF;
                    if (!ms(b)) break;
                    src = dest ^ ((1 << (32 - index)) - 1);
                }
                d[off + p + 4] = (byte) (~(((dest >>> 24) & 1) - 1));
                d[off + p + 3] = (byte) (dest >>> 16);
                d[off + p + 2] = (byte) (dest >>> 8);
                d[off + p + 1] = (byte) dest;
                bufferPos += 5;
            } else {
                prevMask = ((prevMask << 1) & 7) | 1;
                bufferPos++;
            }
        }
        prevPos = bufferPos - prevPos;
        x86State = prevPos > 3 ? 0 : ((prevMask << (prevPos - 1)) & 7);
        return bufferPos;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
