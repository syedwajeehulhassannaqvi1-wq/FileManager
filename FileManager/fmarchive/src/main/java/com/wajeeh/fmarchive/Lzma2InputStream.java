package com.wajeeh.fmarchive;

import java.io.IOException;
import java.io.InputStream;

/** Unpacks LZMA2 data (7z method 21 and the xz filter 21). Reads exactly the bytes of the LZMA2 stream, no more. */
public final class Lzma2InputStream extends InputStream {

    private final InputStream in;
    private final LzmaDecoder dec;
    private final byte[] chunkBuf = new byte[1 << 16];
    private final int[] start = new int[1];
    private boolean needDictReset = true, needProps = true, end;
    private boolean chunkLzma;
    private int chunkLeft;
    private int outPos, outEnd;

    /** @param dictProp the one property byte (0..40); sizeHint = size of the unpacked data or -1 */
    public Lzma2InputStream(InputStream in, int dictProp, long sizeHint) throws IOException {
        if (dictProp < 0 || dictProp > 40) throw new IOException("LZMA2 properties are not valid");
        long ds = dictProp == 40 ? 0xFFFFFFFFL : ((long) (2 | (dictProp & 1))) << (dictProp / 2 + 11);
        if (ds > (1L << 30)) ds = 1L << 30;
        if (sizeHint >= 0 && ds > sizeHint) ds = sizeHint;
        this.in = in;
        this.dec = new LzmaDecoder((int) ds);
    }

    private int u8() throws IOException {
        int c = in.read();
        if (c < 0) throw new IOException("LZMA2 data is cut short");
        return c;
    }

    private void readChunkHeader() throws IOException {
        int control = u8();
        if (control == 0) {
            end = true;
            return;
        }
        if (control >= 0xE0 || control == 1) {
            needProps = true;
            needDictReset = false;
            dec.resetDict();
        } else if (needDictReset) {
            throw new IOException("LZMA2 data is damaged (no dictionary reset)");
        }
        if (dec.hasPending()) throw new IOException("LZMA2 data is damaged (match crosses a chunk)");
        if (control >= 0x80) {
            chunkLeft = ((control & 0x1F) << 16) + (u8() << 8) + u8() + 1;
            int csize = (u8() << 8) + u8() + 1;
            if (control >= 0xC0) {
                needProps = false;
                int p = u8();
                if (!dec.setPropsByte(p) || dec.lc() + dec.lp() > 4) throw new IOException("LZMA2 properties are not valid");
            } else if (needProps) {
                throw new IOException("LZMA2 data is damaged (no properties)");
            } else if (control >= 0xA0) {
                dec.resetState();
            }
            int got = 0;
            while (got < csize) {
                int r = in.read(chunkBuf, got, csize - got);
                if (r <= 0) throw new IOException("LZMA2 data is cut short");
                got += r;
            }
            dec.startChunk(chunkBuf, csize);
            chunkLzma = true;
        } else {
            if (control > 2) throw new IOException("LZMA2 data is damaged (bad control byte)");
            chunkLeft = (u8() << 8) + u8() + 1;
            chunkLzma = false;
        }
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
        while (outPos == outEnd) {
            if (end) return -1;
            if (chunkLeft == 0) {
                readChunkHeader();
                continue;
            }
            int want = Math.min(chunkLeft, 1 << 16);
            int n;
            try {
                n = chunkLzma ? dec.decode(want, start) : dec.copyUncompressed(in, want, start);
            } catch (OutOfMemoryError e) {
                throw new IOException("Not enough memory to unpack this file");
            }
            if (n <= 0) throw new IOException("LZMA2 data is damaged");
            chunkLeft -= n;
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
