package com.wajeeh.fmarchive;

import java.io.IOException;
import java.io.InputStream;

/**
 * Unpacks raw LZMA data as used inside 7z files (5 property bytes are given separately,
 * the size of the unpacked data is known from the 7z header).
 */
public final class LzmaInputStream extends InputStream {

    private final InputStream in;
    private final LzmaDecoder dec;
    private long remaining;          // -1 = unknown (read until the end marker)
    private boolean started, done;
    private final int[] start = new int[1];
    private int outPos, outEnd;

    /** @param props the 5 bytes: lc/lp/pb byte and the 4-byte little-endian dictionary size */
    public LzmaInputStream(InputStream in, byte[] props, long unpackSize) throws IOException {
        if (props == null || props.length < 5) throw new IOException("LZMA properties are missing");
        long ds = (props[1] & 0xFFL) | ((props[2] & 0xFFL) << 8) | ((props[3] & 0xFFL) << 16) | ((props[4] & 0xFFL) << 24);
        if (ds > (1L << 30)) ds = 1L << 30;
        if (unpackSize >= 0 && ds > unpackSize) ds = unpackSize;
        this.in = in;
        this.dec = new LzmaDecoder((int) ds);
        if (!dec.setPropsByte(props[0] & 0xFF)) throw new IOException("LZMA properties are not valid");
        this.remaining = unpackSize;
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
        if (outPos == outEnd) {
            if (done || remaining == 0) return -1;
            if (!started) {
                started = true;
                dec.startStream(in);
            }
            int want = remaining < 0 ? 1 << 16 : (int) Math.min(remaining, 1 << 16);
            int n;
            try {
                n = dec.decode(want, start);
            } catch (OutOfMemoryError e) {
                throw new IOException("Not enough memory to unpack this file");
            }
            if (n <= 0) {
                done = true;
                if (remaining > 0) throw new IOException("LZMA data ended early");
                return -1;
            }
            if (remaining > 0) remaining -= n;
            outPos = start[0];
            outEnd = outPos + n;
        }
        int n = Math.min(len, outEnd - outPos);
        System.arraycopy(dec.dict(), outPos, b, off, n);
        outPos += n;
        return n;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
