package com.wajeeh.fmarchive;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * Unpacks .xz files (also several streams one after another, and .tar.xz when combined with TarInputStream).
 * Filters: LZMA2, Delta, x86, ARM, ARM Thumb, PowerPC, SPARC. Every check (CRC32, CRC64, SHA-256)
 * and the block index are verified. Damaged data gives a clean IOException.
 */
public final class XZInputStream extends InputStream {

    private static final byte[] MAGIC = {(byte) 0xFD, '7', 'z', 'X', 'Z', 0};

    /** Counts what is taken from the source, so block sizes can be checked. */
    private static final class Counting extends InputStream {
        final InputStream in;
        long count;

        Counting(InputStream in) {
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            int c = in.read();
            if (c >= 0) count++;
            return c;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) count += n;
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private final Counting in;
    private boolean started;
    private boolean finished;
    private int checkType;
    private int streamFlags;

    // current block
    private InputStream blockIn;
    private long blockStartCount;
    private int blockHeaderSize;
    private long declaredCompressed = -1, declaredUncompressed = -1;
    private long blockUncompressed;
    private CRC32 crc32;
    private Crc64 crc64;
    private MessageDigest sha;

    // index check
    private long blockCount;
    private long[] recUnpadded = new long[16];
    private long[] recUncompressed = new long[16];
    private long streamBlockStart;      // value of in.count at the first block of the stream

    public XZInputStream(InputStream raw) {
        this.in = new Counting(new BufferedInputStream(raw, 1 << 16));
    }

    // ------------------------------------------------------------------ small readers

    private int u8() throws IOException {
        int c = in.read();
        if (c < 0) throw new IOException("The xz file is cut short");
        return c;
    }

    private void readFully(byte[] b, int off, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int r = in.read(b, off + got, len - got);
            if (r <= 0) throw new IOException("The xz file is cut short");
            got += r;
        }
    }

    private long vli() throws IOException {
        long v = 0;
        for (int i = 0; i < 9; i++) {
            int c = u8();
            v |= (long) (c & 0x7F) << (7 * i);
            if ((c & 0x80) == 0) {
                if (c == 0 && i > 0) throw new IOException("The xz file is damaged (bad number)");
                return v;
            }
        }
        throw new IOException("The xz file is damaged (bad number)");
    }

    private static long vli(byte[] a, int[] pos, int end) throws IOException {
        long v = 0;
        for (int i = 0; i < 9; i++) {
            if (pos[0] >= end) throw new IOException("The xz file is damaged (block header)");
            int c = a[pos[0]++] & 0xFF;
            v |= (long) (c & 0x7F) << (7 * i);
            if ((c & 0x80) == 0) {
                if (c == 0 && i > 0) throw new IOException("The xz file is damaged (bad number)");
                return v;
            }
        }
        throw new IOException("The xz file is damaged (bad number)");
    }

    private static int le32(byte[] a, int o) {
        return (a[o] & 0xFF) | ((a[o + 1] & 0xFF) << 8) | ((a[o + 2] & 0xFF) << 16) | ((a[o + 3] & 0xFF) << 24);
    }

    private static int crcOf(byte[] a, int off, int len) {
        CRC32 c = new CRC32();
        c.update(a, off, len);
        return (int) c.getValue();
    }

    private static int checkSize(int type) throws IOException {
        switch (type) {
            case 0:
                return 0;
            case 1:
                return 4;
            case 4:
                return 8;
            case 10:
                return 32;
            default:
                if (type >= 0 && type <= 15) return type < 4 ? 4 * (1 << ((type - 1) / 3)) : 4 * (1 << ((type - 1) / 3));
                throw new IOException("The xz file uses an unknown check type");
        }
    }

    // ------------------------------------------------------------------ stream structure

    /** Reads the 12 byte stream header. first4 may already hold its first 4 bytes. */
    private void readStreamHeader(byte[] first4) throws IOException {
        byte[] h = new byte[12];
        if (first4 != null) System.arraycopy(first4, 0, h, 0, 4);
        readFully(h, first4 != null ? 4 : 0, first4 != null ? 8 : 12);
        for (int i = 0; i < 6; i++) if (h[i] != MAGIC[i]) throw new IOException("This is not an xz file");
        if (h[6] != 0 || (h[7] & 0xF0) != 0) throw new IOException("The xz file is damaged (stream flags)");
        if (crcOf(h, 6, 2) != le32(h, 8)) throw new IOException("The xz file is damaged (header CRC)");
        streamFlags = ((h[6] & 0xFF) << 8) | (h[7] & 0xFF);
        checkType = h[7] & 0x0F;
        checkSize(checkType);
        blockCount = 0;
        streamBlockStart = in.count;
    }

    /** Returns false when the end of the data is reached. */
    private boolean nextBlock() throws IOException {
        while (true) {
            if (!started) {
                started = true;
                readStreamHeader(null);
            }
            int sizeByte = u8();
            if (sizeByte == 0) {
                readIndexAndFooter();
                // stream padding or the next stream
                byte[] four = new byte[4];
                while (true) {
                    int c = in.read();
                    if (c < 0) {
                        finished = true;
                        return false;
                    }
                    four[0] = (byte) c;
                    readFully(four, 1, 3);
                    if (four[0] == 0 && four[1] == 0 && four[2] == 0 && four[3] == 0) continue;
                    break;
                }
                readStreamHeader(four);
                continue;
            }
            openBlock(sizeByte);
            return true;
        }
    }

    private void openBlock(int sizeByte) throws IOException {
        int hdrLen = (sizeByte + 1) * 4;
        byte[] h = new byte[hdrLen];
        h[0] = (byte) sizeByte;
        readFully(h, 1, hdrLen - 1);
        if (crcOf(h, 0, hdrLen - 4) != le32(h, hdrLen - 4)) throw new IOException("The xz file is damaged (block header CRC)");
        int flags = h[1] & 0xFF;
        if ((flags & 0x3C) != 0) throw new IOException("The xz file uses something this app cannot open (block flags)");
        int nf = (flags & 3) + 1;
        int[] pos = {2};
        int end = hdrLen - 4;
        declaredCompressed = (flags & 0x40) != 0 ? vli(h, pos, end) : -1;
        declaredUncompressed = (flags & 0x80) != 0 ? vli(h, pos, end) : -1;
        long[] ids = new long[nf];
        byte[][] props = new byte[nf][];
        for (int i = 0; i < nf; i++) {
            ids[i] = vli(h, pos, end);
            long pl = vli(h, pos, end);
            if (pl > end - pos[0]) throw new IOException("The xz file is damaged (filter properties)");
            props[i] = Arrays.copyOfRange(h, pos[0], pos[0] + (int) pl);
            pos[0] += (int) pl;
        }
        for (int i = pos[0]; i < end; i++) if (h[i] != 0) throw new IOException("The xz file is damaged (block header padding)");
        if (ids[nf - 1] != 0x21) throw new IOException("The xz file is damaged (last filter must be LZMA2)");
        for (int i = 0; i < nf - 1; i++) if (ids[i] == 0x21) throw new IOException("The xz file is damaged (LZMA2 in the middle)");

        blockHeaderSize = hdrLen;
        blockStartCount = in.count;
        if (props[nf - 1].length != 1) throw new IOException("The xz file is damaged (LZMA2 properties)");
        InputStream s = new Lzma2InputStream(in, props[nf - 1][0] & 0xFF, declaredUncompressed);
        for (int i = nf - 2; i >= 0; i--) s = wrapFilter(s, ids[i], props[i]);
        blockIn = s;
        blockUncompressed = 0;
        crc32 = checkType == 1 ? new CRC32() : null;
        crc64 = checkType == 4 ? new Crc64() : null;
        sha = null;
        if (checkType == 10) {
            try {
                sha = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IOException("SHA-256 is not available");
            }
        }
    }

    private static InputStream wrapFilter(InputStream s, long id, byte[] props) throws IOException {
        if (id == 0x03) {
            if (props.length != 1) throw new IOException("The xz file is damaged (delta properties)");
            return new DeltaInputStream(s, (props[0] & 0xFF) + 1);
        }
        int type;
        switch ((int) id) {
            case 0x04:
                type = BcjInputStream.X86;
                break;
            case 0x05:
                type = BcjInputStream.PPC;
                break;
            case 0x07:
                type = BcjInputStream.ARM;
                break;
            case 0x08:
                type = BcjInputStream.ARMT;
                break;
            case 0x09:
                type = BcjInputStream.SPARC;
                break;
            default:
                throw new IOException("The xz file uses a filter this app cannot open (id " + id + ")");
        }
        if (props.length != 0) throw new IOException("The xz file uses a start offset for the filter, which this app cannot open");
        return new BcjInputStream(s, type);
    }

    private void endBlock() throws IOException {
        long compressed = in.count - blockStartCount;
        if (declaredCompressed >= 0 && declaredCompressed != compressed) throw new IOException("The xz file is damaged (block size)");
        if (declaredUncompressed >= 0 && declaredUncompressed != blockUncompressed) throw new IOException("The xz file is damaged (unpacked size)");
        long padding = (4 - (compressed & 3)) & 3;
        for (long i = 0; i < padding; i++) if (u8() != 0) throw new IOException("The xz file is damaged (block padding)");
        int cs = checkSize(checkType);
        byte[] chk = new byte[cs];
        readFully(chk, 0, cs);
        if (checkType == 1) {
            if ((int) crc32.getValue() != le32(chk, 0)) throw new IOException("The xz file is damaged (CRC32 does not match)");
        } else if (checkType == 4) {
            long v = crc64.value();
            for (int i = 0; i < 8; i++) if (chk[i] != (byte) (v >>> (8 * i))) throw new IOException("The xz file is damaged (CRC64 does not match)");
        } else if (checkType == 10) {
            if (!Arrays.equals(sha.digest(), chk)) throw new IOException("The xz file is damaged (SHA-256 does not match)");
        }
        if (blockCount == recUnpadded.length) {
            recUnpadded = Arrays.copyOf(recUnpadded, recUnpadded.length * 2);
            recUncompressed = Arrays.copyOf(recUncompressed, recUncompressed.length * 2);
        }
        recUnpadded[(int) blockCount] = blockHeaderSize + compressed + cs;
        recUncompressed[(int) blockCount] = blockUncompressed;
        blockCount++;
        blockIn = null;
    }

    private void readIndexAndFooter() throws IOException {
        long indexStart = in.count - 1;    // the 0x00 indicator is already read
        CRC32 crc = new CRC32();
        crc.update(0);
        long n = vliCrc(crc);
        if (n != blockCount) throw new IOException("The xz file is damaged (index does not match the blocks)");
        for (long i = 0; i < n; i++) {
            long unpadded = vliCrc(crc);
            long uncomp = vliCrc(crc);
            if (unpadded != recUnpadded[(int) i] || uncomp != recUncompressed[(int) i]) {
                throw new IOException("The xz file is damaged (index does not match the blocks)");
            }
        }
        long used = in.count - indexStart;
        int pad = (int) ((4 - (used & 3)) & 3);
        for (int i = 0; i < pad; i++) {
            int c = u8();
            if (c != 0) throw new IOException("The xz file is damaged (index padding)");
            crc.update(c);
        }
        byte[] c4 = new byte[4];
        readFully(c4, 0, 4);
        if ((int) crc.getValue() != le32(c4, 0)) throw new IOException("The xz file is damaged (index CRC)");
        long indexSize = in.count - indexStart;
        byte[] f = new byte[12];
        readFully(f, 0, 12);
        if (crcOf(f, 4, 6) != le32(f, 0)) throw new IOException("The xz file is damaged (footer CRC)");
        long backward = ((le32(f, 4) & 0xFFFFFFFFL) + 1) * 4;
        if (backward != indexSize) throw new IOException("The xz file is damaged (footer)");
        if ((((f[8] & 0xFF) << 8) | (f[9] & 0xFF)) != streamFlags) throw new IOException("The xz file is damaged (footer flags)");
        if (f[10] != 'Y' || f[11] != 'Z') throw new IOException("The xz file is damaged (footer)");
    }

    private long vliCrc(CRC32 crc) throws IOException {
        long v = 0;
        for (int i = 0; i < 9; i++) {
            int c = u8();
            crc.update(c);
            v |= (long) (c & 0x7F) << (7 * i);
            if ((c & 0x80) == 0) {
                if (c == 0 && i > 0) throw new IOException("The xz file is damaged (bad number)");
                return v;
            }
        }
        throw new IOException("The xz file is damaged (bad number)");
    }

    // ------------------------------------------------------------------ InputStream

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n <= 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        while (true) {
            if (finished) return -1;
            if (blockIn == null) {
                if (!nextBlock()) return -1;
            }
            int n = blockIn.read(b, off, len);
            if (n > 0) {
                blockUncompressed += n;
                if (crc32 != null) crc32.update(b, off, n);
                if (crc64 != null) crc64.update(b, off, n);
                if (sha != null) sha.update(b, off, n);
                return n;
            }
            endBlock();
        }
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
