package com.wajeeh.fmarchive;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Reads 7z archives. Written for this project from the public 7z format description.
 * Methods: Copy, LZMA, LZMA2, Deflate, BZip2, Delta, x86 / ARM / ARM Thumb / PowerPC / SPARC converters
 * and AES-256 (password, also for encrypted file names).
 * Use: getNextEntry() and then read() until -1, like going through a zip stream.
 */
public final class SevenZReader implements Closeable {

    private static final int MAX_HEADER = 1 << 26;
    private static final int MAX_COUNT = 1 << 20;
    private static final int MAX_CODERS = 32;

    private final RandomAccessFile raf;
    private final long fileLength;
    private final String password;

    private Streams main;
    private SevenZEntry[] entries = new SevenZEntry[0];

    // reading state
    private int nextIndex;
    private SevenZEntry cur;
    private long curLeft;
    private CRC32 curCrc;
    private int openFolder = -1;
    private InputStream folderIn;

    // ------------------------------------------------------------------ structures

    private static final class Coder {
        String id;
        int numIn = 1, numOut = 1;
        byte[] props = new byte[0];
    }

    private static final class Folder {
        Coder[] coders;
        int totalIn, totalOut;
        int[] bindIn = new int[0], bindOut = new int[0];
        int[] packed = new int[0];
        long[] unpack;
        boolean hasCrc;
        int crc;
        int firstPack;
        int numSub = 1;
        long[] subSize;
        boolean[] subHasCrc;
        int[] subCrc;

        boolean encrypted() {
            for (Coder c : coders) if ("06f10701".equals(c.id)) return true;
            return false;
        }

        int mainOut() throws IOException {
            for (int o = 0; o < totalOut; o++) {
                boolean bound = false;
                for (int b : bindOut) if (b == o) bound = true;
                if (!bound) return o;
            }
            throw new IOException("The 7z file is damaged (folder)");
        }
    }

    private static final class Streams {
        long packPos;
        long[] packSizes = new long[0];
        Folder[] folders = new Folder[0];
    }

    /** A reader over a byte array with the 7z number format. */
    private static final class Buf {
        final byte[] a;
        int p;
        final int end;

        Buf(byte[] a) {
            this.a = a;
            this.end = a.length;
        }

        int left() {
            return end - p;
        }

        int u8() throws IOException {
            if (p >= end) throw new IOException("The 7z header is damaged (too short)");
            return a[p++] & 0xFF;
        }

        int u32() throws IOException {
            if (left() < 4) throw new IOException("The 7z header is damaged (too short)");
            int v = (a[p] & 0xFF) | ((a[p + 1] & 0xFF) << 8) | ((a[p + 2] & 0xFF) << 16) | ((a[p + 3] & 0xFF) << 24);
            p += 4;
            return v;
        }

        long u64() throws IOException {
            long lo = u32() & 0xFFFFFFFFL;
            long hi = u32() & 0xFFFFFFFFL;
            return lo | (hi << 32);
        }

        long number() throws IOException {
            int first = u8();
            int mask = 0x80;
            long value = 0;
            for (int i = 0; i < 8; i++) {
                if ((first & mask) == 0) {
                    long high = first & (mask - 1);
                    return value + (high << (8 * i));
                }
                value |= (long) u8() << (8 * i);
                mask >>>= 1;
            }
            return value;
        }

        /** A number that is used as a count: must not be negative or bigger than max. */
        int count(long max) throws IOException {
            long n = number();
            if (n < 0 || n > max) throw new IOException("The 7z header is damaged (bad count)");
            return (int) n;
        }

        long size() throws IOException {
            long n = number();
            if (n < 0) throw new IOException("The 7z header is damaged (bad size)");
            return n;
        }

        boolean[] bits(int n) throws IOException {
            boolean[] r = new boolean[n];
            int cur = 0, mask = 0;
            for (int i = 0; i < n; i++) {
                if (mask == 0) {
                    cur = u8();
                    mask = 0x80;
                }
                r[i] = (cur & mask) != 0;
                mask >>>= 1;
            }
            return r;
        }

        boolean[] definedBits(int n) throws IOException {
            int all = u8();
            if (all != 0) {
                boolean[] r = new boolean[n];
                Arrays.fill(r, true);
                return r;
            }
            return bits(n);
        }

        void skip(long n) throws IOException {
            if (n < 0 || n > left()) throw new IOException("The 7z header is damaged (too short)");
            p += (int) n;
        }
    }

    // ------------------------------------------------------------------ open

    public SevenZReader(java.io.File file) throws IOException {
        this(file, null);
    }

    public SevenZReader(java.io.File file, String password) throws IOException {
        this.password = password;
        this.raf = new RandomAccessFile(file, "r");
        boolean ok = false;
        try {
            this.fileLength = raf.length();
            try {
                readHeaders();
            } catch (OutOfMemoryError e) {
                throw new IOException("Not enough memory to open this 7z file");
            }
            ok = true;
        } finally {
            if (!ok) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static int crcOf(byte[] a, int off, int len) {
        CRC32 c = new CRC32();
        c.update(a, off, len);
        return (int) c.getValue();
    }

    private void readHeaders() throws IOException {
        if (fileLength < 32) throw new IOException("This is not a 7z file");
        byte[] sh = new byte[32];
        raf.seek(0);
        raf.readFully(sh);
        byte[] sig = {'7', 'z', (byte) 0xBC, (byte) 0xAF, 0x27, 0x1C};
        for (int i = 0; i < 6; i++) if (sh[i] != sig[i]) throw new IOException("This is not a 7z file");
        if (sh[6] != 0) throw new IOException("This 7z file is from a newer version and cannot be opened");
        Buf sb = new Buf(sh);
        sb.p = 8;
        int startCrc = sb.u32();
        if (crcOf(sh, 12, 20) != startCrc) throw new IOException("The 7z file is damaged (start header CRC)");
        long off = sb.u64();
        long size = sb.u64();
        int hcrc = sb.u32();
        if (size == 0) return;   // empty archive
        if (off < 0 || size < 0 || size > MAX_HEADER || 32 + off + size > fileLength || 32 + off < 0) {
            throw new IOException("The 7z file is damaged (header position) or cut short");
        }
        byte[] hb = new byte[(int) size];
        raf.seek(32 + off);
        raf.readFully(hb);
        if (crcOf(hb, 0, hb.length) != hcrc) throw new IOException("The 7z file is damaged (header CRC)");

        Buf b = new Buf(hb);
        boolean headerEncrypted = false;
        for (int depth = 0; depth < 4; depth++) {
            try {
                int id = b.u8();
                if (id == 0x01) {
                    readHeader(b);
                    return;
                }
                if (id != 0x17) throw new IOException("The 7z file is damaged (unknown header type)");
            } catch (SevenZPasswordException e) {
                throw e;
            } catch (IOException e) {
                // garbage after decrypting the header means the password did not fit
                if (headerEncrypted) throw new SevenZPasswordException(true);
                throw e;
            } catch (RuntimeException e) {
                if (headerEncrypted) throw new SevenZPasswordException(true);
                throw new IOException("The 7z header is damaged: " + e);
            }
            Streams es;
            try {
                es = readStreamsInfo(b);
            } catch (IOException e) {
                if (headerEncrypted) throw new SevenZPasswordException(true);
                throw e;
            }
            if (es.folders.length < 1) throw new IOException("The 7z file is damaged (no header data)");
            Folder f = es.folders[0];
            if (f.encrypted()) headerEncrypted = true;
            long total = f.unpack[f.mainOut()];
            if (total > MAX_HEADER) throw new IOException("The 7z file is damaged (header too big)");
            byte[] dec = new byte[(int) total];
            InputStream in = null;
            try {
                in = folderStream(es, f);
                int got = 0;
                while (got < dec.length) {
                    int r = in.read(dec, got, dec.length - got);
                    if (r <= 0) throw new IOException("The 7z header is cut short");
                    got += r;
                }
                if (f.hasCrc && crcOf(dec, 0, dec.length) != f.crc) throw new IOException("The 7z header does not match its CRC");
            } catch (SevenZPasswordException e) {
                throw e;
            } catch (IOException e) {
                if (f.encrypted()) throw new SevenZPasswordException(true);
                throw e;
            } catch (RuntimeException e) {
                if (f.encrypted()) throw new SevenZPasswordException(true);
                throw new IOException("The 7z header is damaged: " + e);
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
            }
            b = new Buf(dec);
        }
        throw new IOException("The 7z file is damaged (header nested too deep)");
    }

    // ------------------------------------------------------------------ header parsing

    private void readHeader(Buf b) throws IOException {
        int id = b.u8();
        if (id == 0x02) {
            while (true) {
                long t = b.number();
                if (t == 0) break;
                b.skip(b.size());
            }
            id = b.u8();
        }
        if (id == 0x03) {
            readStreamsInfo(b);
            id = b.u8();
        }
        if (id == 0x04) {
            main = readStreamsInfo(b);
            id = b.u8();
        }
        if (id == 0x05) {
            readFiles(b);
            id = b.u8();
        }
        if (id != 0x00) throw new IOException("The 7z header is damaged (unexpected block)");
        if (main == null) main = new Streams();
        if (entries.length == 0) return;
        // give the data streams to the files, in order
        int fi = 0, si = 0;
        for (SevenZEntry e : entries) {
            if (!e.hasStream) continue;
            while (fi < main.folders.length && si >= main.folders[fi].numSub) {
                fi++;
                si = 0;
            }
            if (fi >= main.folders.length) throw new IOException("The 7z header is damaged (more files than data)");
            Folder f = main.folders[fi];
            e.folder = fi;
            e.size = f.subSize[si];
            e.hasCrc = f.subHasCrc[si];
            e.crc = f.subCrc[si];
            si++;
        }
    }

    private Streams readStreamsInfo(Buf b) throws IOException {
        Streams s = new Streams();
        int id = b.u8();
        if (id == 0x06) {
            readPackInfo(b, s);
            id = b.u8();
        }
        if (id == 0x07) {
            readUnpackInfo(b, s);
            id = b.u8();
        } else {
            s.folders = new Folder[0];
        }
        if (id == 0x08) {
            readSubStreams(b, s);
            id = b.u8();
        } else {
            for (Folder f : s.folders) {
                f.numSub = 1;
                f.subSize = new long[]{f.unpack[f.mainOut()]};
                f.subHasCrc = new boolean[]{f.hasCrc};
                f.subCrc = new int[]{f.crc};
            }
        }
        if (id != 0x00) throw new IOException("The 7z header is damaged (streams info)");
        // where each folder's packed data starts
        int pi = 0;
        for (Folder f : s.folders) {
            f.firstPack = pi;
            pi += f.packed.length;
        }
        if (pi > s.packSizes.length) throw new IOException("The 7z header is damaged (packed streams)");
        return s;
    }

    private void readPackInfo(Buf b, Streams s) throws IOException {
        s.packPos = b.size();
        int n = b.count(Math.min(b.left(), MAX_COUNT));
        s.packSizes = new long[n];
        while (true) {
            int id = b.u8();
            if (id == 0x00) break;
            if (id == 0x09) {
                for (int i = 0; i < n; i++) s.packSizes[i] = b.size();
            } else if (id == 0x0A) {
                readDigests(b, n);
            } else {
                throw new IOException("The 7z header is damaged (pack info)");
            }
        }
    }

    /** Reads a digest list; returns which are defined and puts the values in the result array (as defined order). */
    private int[] lastDigests;

    private boolean[] readDigests(Buf b, int n) throws IOException {
        boolean[] def = b.definedBits(n);
        int[] vals = new int[n];
        for (int i = 0; i < n; i++) if (def[i]) vals[i] = b.u32();
        lastDigests = vals;
        return def;
    }

    private void readUnpackInfo(Buf b, Streams s) throws IOException {
        if (b.u8() != 0x0B) throw new IOException("The 7z header is damaged (folders)");
        int n = b.count(Math.min(b.left(), MAX_COUNT));
        if (b.u8() != 0) throw new IOException("The 7z file uses external header data, which this app cannot open");
        s.folders = new Folder[n];
        for (int i = 0; i < n; i++) s.folders[i] = readFolder(b);
        if (b.u8() != 0x0C) throw new IOException("The 7z header is damaged (unpack sizes)");
        for (Folder f : s.folders) {
            f.unpack = new long[f.totalOut];
            for (int j = 0; j < f.totalOut; j++) f.unpack[j] = b.size();
        }
        while (true) {
            int id = b.u8();
            if (id == 0x00) break;
            if (id == 0x0A) {
                boolean[] def = readDigests(b, n);
                int[] vals = lastDigests;
                for (int i = 0; i < n; i++) {
                    s.folders[i].hasCrc = def[i];
                    s.folders[i].crc = vals[i];
                }
            } else {
                throw new IOException("The 7z header is damaged (unpack info)");
            }
        }
    }

    private Folder readFolder(Buf b) throws IOException {
        Folder f = new Folder();
        int nc = b.count(MAX_CODERS);
        if (nc < 1) throw new IOException("The 7z header is damaged (no coders)");
        f.coders = new Coder[nc];
        for (int i = 0; i < nc; i++) {
            int flags = b.u8();
            if ((flags & 0x80) != 0) throw new IOException("The 7z file uses a method layout this app cannot open");
            Coder c = new Coder();
            int idSize = flags & 0x0F;
            if (b.left() < idSize) throw new IOException("The 7z header is damaged (method id)");
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < idSize; k++) {
                int v = b.u8();
                sb.append(Character.forDigit(v >> 4, 16)).append(Character.forDigit(v & 15, 16));
            }
            c.id = sb.toString();
            if ((flags & 0x10) != 0) {
                c.numIn = b.count(MAX_CODERS);
                c.numOut = b.count(MAX_CODERS);
            }
            if ((flags & 0x20) != 0) {
                int pl = b.count(b.left());
                c.props = Arrays.copyOfRange(b.a, b.p, b.p + pl);
                b.p += pl;
            }
            f.coders[i] = c;
            f.totalIn += c.numIn;
            f.totalOut += c.numOut;
        }
        if (f.totalIn > MAX_CODERS * 2 || f.totalOut > MAX_CODERS * 2 || f.totalOut < 1) {
            throw new IOException("The 7z header is damaged (too many streams)");
        }
        int nb = f.totalOut - 1;
        if (nb > f.totalIn) throw new IOException("The 7z header is damaged (bind pairs)");
        f.bindIn = new int[nb];
        f.bindOut = new int[nb];
        for (int i = 0; i < nb; i++) {
            f.bindIn[i] = b.count(f.totalIn - 1);
            f.bindOut[i] = b.count(f.totalOut - 1);
        }
        int np = f.totalIn - nb;
        if (np < 1) throw new IOException("The 7z header is damaged (packed streams)");
        f.packed = new int[np];
        if (np == 1) {
            boolean found = false;
            for (int i = 0; i < f.totalIn && !found; i++) {
                boolean bound = false;
                for (int x : f.bindIn) if (x == i) bound = true;
                if (!bound) {
                    f.packed[0] = i;
                    found = true;
                }
            }
            if (!found) throw new IOException("The 7z header is damaged (packed stream)");
        } else {
            for (int i = 0; i < np; i++) f.packed[i] = b.count(f.totalIn - 1);
        }
        return f;
    }

    private void readSubStreams(Buf b, Streams s) throws IOException {
        Folder[] fs = s.folders;
        for (Folder f : fs) f.numSub = 1;
        int id = b.u8();
        if (id == 0x0D) {
            long all = 0;
            for (Folder f : fs) {
                f.numSub = b.count(MAX_COUNT);
                all += f.numSub;
                if (all > 2L * MAX_COUNT) throw new IOException("The 7z header is damaged (too many files)");
            }
            id = b.u8();
        }
        for (Folder f : fs) {
            f.subSize = new long[f.numSub];
            f.subHasCrc = new boolean[f.numSub];
            f.subCrc = new int[f.numSub];
            if (f.numSub == 0) continue;
            long total = f.unpack[f.mainOut()];
            long sum = 0;
            for (int j = 0; j < f.numSub - 1; j++) {
                if (id != 0x09) throw new IOException("The 7z header is damaged (sizes missing)");
                long v = b.size();
                f.subSize[j] = v;
                sum += v;
                if (sum < 0 || sum > total) throw new IOException("The 7z header is damaged (sizes)");
            }
            f.subSize[f.numSub - 1] = total - sum;
        }
        if (id == 0x09) id = b.u8();
        int need = 0;
        for (Folder f : fs) {
            if (f.numSub == 1 && f.hasCrc) {
                f.subHasCrc[0] = true;
                f.subCrc[0] = f.crc;
            } else {
                need += f.numSub;
            }
        }
        while (id != 0x00) {
            if (id == 0x0A) {
                boolean[] def = readDigests(b, need);
                int[] vals = lastDigests;
                int k = 0;
                for (Folder f : fs) {
                    if (f.numSub == 1 && f.hasCrc) continue;
                    for (int j = 0; j < f.numSub; j++, k++) {
                        f.subHasCrc[j] = def[k];
                        f.subCrc[j] = vals[k];
                    }
                }
            } else {
                throw new IOException("The 7z header is damaged (sub streams)");
            }
            id = b.u8();
        }
    }

    private void readFiles(Buf b) throws IOException {
        int n = b.count(Math.min(b.left(), MAX_COUNT));
        SevenZEntry[] es = new SevenZEntry[n];
        for (int i = 0; i < n; i++) es[i] = new SevenZEntry();
        boolean[] emptyStream = new boolean[n];
        boolean[] emptyFile = null;
        int numEmpty = 0;
        while (true) {
            long type = b.number();
            if (type == 0) break;
            long size = b.size();
            if (size > b.left()) throw new IOException("The 7z header is damaged (file property)");
            int endPos = b.p + (int) size;
            switch ((int) Math.min(type, 255)) {
                case 0x0E:
                    emptyStream = b.bits(n);
                    numEmpty = 0;
                    for (boolean x : emptyStream) if (x) numEmpty++;
                    break;
                case 0x0F:
                    emptyFile = b.bits(numEmpty);
                    break;
                case 0x11: {
                    if (b.u8() != 0) throw new IOException("The 7z file uses external names, which this app cannot open");
                    for (int i = 0; i < n; i++) {
                        StringBuilder sb = new StringBuilder();
                        while (true) {
                            if (b.p + 2 > endPos) throw new IOException("The 7z header is damaged (names)");
                            int lo = b.u8();
                            int hi = b.u8();
                            int ch = lo | (hi << 8);
                            if (ch == 0) break;
                            sb.append((char) ch);
                        }
                        es[i].name = sb.toString();
                    }
                    break;
                }
                case 0x14: {
                    boolean[] def = b.definedBits(n);
                    if (b.u8() != 0) throw new IOException("The 7z file uses external times, which this app cannot open");
                    for (int i = 0; i < n; i++) {
                        if (!def[i]) continue;
                        long ft = b.u64();
                        es[i].hasMtime = true;
                        es[i].mtime = (ft >>> 1) / 5000L - 11644473600000L;
                    }
                    break;
                }
                case 0x15: {
                    boolean[] def = b.definedBits(n);
                    if (b.u8() != 0) throw new IOException("The 7z file uses external attributes, which this app cannot open");
                    for (int i = 0; i < n; i++) {
                        if (!def[i]) continue;
                        es[i].hasAttributes = true;
                        es[i].attributes = b.u32();
                    }
                    break;
                }
                default:
                    break;
            }
            b.p = endPos;
        }
        int ei = 0;
        for (int i = 0; i < n; i++) {
            SevenZEntry e = es[i];
            if (emptyStream[i]) {
                e.hasStream = false;
                boolean isEmptyFile = emptyFile != null && ei < emptyFile.length && emptyFile[ei];
                e.directory = !isEmptyFile;
                ei++;
            } else {
                e.hasStream = true;
            }
            if (!e.hasStream && e.hasAttributes && (e.attributes & 0x10) != 0) e.directory = true;
        }
        entries = es;
    }

    // ------------------------------------------------------------------ decoding

    /** Part of the archive file, as a stream. */
    private final class PackStream extends InputStream {
        private long pos;
        private long left;
        private final byte[] buf = new byte[1 << 15];
        private int bp, be;

        PackStream(long off, long len) {
            this.pos = off;
            this.left = len;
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
            if (bp == be) {
                if (left <= 0) return -1;
                int want = (int) Math.min(buf.length, left);
                raf.seek(pos);
                int r = raf.read(buf, 0, want);
                if (r <= 0) throw new IOException("The 7z file is cut short");
                pos += r;
                left -= r;
                bp = 0;
                be = r;
            }
            int n = Math.min(len, be - bp);
            System.arraycopy(buf, bp, b, off, n);
            bp += n;
            return n;
        }
    }

    private static final class Limited extends InputStream {
        private final InputStream in;
        private long left;

        Limited(InputStream in, long left) {
            this.in = in;
            this.left = left;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private InputStream packStream(Streams s, int index) throws IOException {
        if (index < 0 || index >= s.packSizes.length) throw new IOException("The 7z header is damaged (packed stream)");
        long off = 32 + s.packPos;
        for (int j = 0; j < index; j++) off += s.packSizes[j];
        long len = s.packSizes[index];
        if (off < 0 || len < 0 || off + len > fileLength || off + len < 0) throw new IOException("The 7z file is cut short");
        return new PackStream(off, len);
    }

    private InputStream folderStream(Streams s, Folder f) throws IOException {
        return outStream(s, f, f.mainOut(), 0);
    }

    private InputStream outStream(Streams s, Folder f, int outIdx, int depth) throws IOException {
        if (depth > f.coders.length) throw new IOException("The 7z header is damaged (coder loop)");
        int inBase = 0, outBase = 0, ci = -1;
        for (int i = 0; i < f.coders.length; i++) {
            Coder c = f.coders[i];
            if (outIdx >= outBase && outIdx < outBase + c.numOut) {
                ci = i;
                break;
            }
            inBase += c.numIn;
            outBase += c.numOut;
        }
        if (ci < 0) throw new IOException("The 7z header is damaged (coder)");
        Coder c = f.coders[ci];
        if (c.numIn != 1 || c.numOut != 1) throw new IOException("The 7z file uses a method this app cannot open (id " + c.id + ")");
        InputStream src = null;
        for (int i = 0; i < f.bindIn.length; i++) {
            if (f.bindIn[i] == inBase) src = outStream(s, f, f.bindOut[i], depth + 1);
        }
        if (src == null) {
            for (int j = 0; j < f.packed.length; j++) {
                if (f.packed[j] == inBase) src = packStream(s, f.firstPack + j);
            }
        }
        if (src == null) throw new IOException("The 7z header is damaged (unconnected coder)");
        return decoder(c, src, f.unpack[outIdx]);
    }

    private InputStream decoder(Coder c, InputStream src, long size) throws IOException {
        String id = c.id;
        if (id.equals("00")) return new Limited(src, size);
        if (id.equals("030101")) return new LzmaInputStream(src, c.props, size);
        if (id.equals("21")) {
            if (c.props.length < 1) throw new IOException("The 7z header is damaged (LZMA2 properties)");
            return new Lzma2InputStream(src, c.props[0] & 0xFF, size);
        }
        if (id.equals("03")) {
            int d = c.props.length >= 1 ? (c.props[0] & 0xFF) + 1 : 1;
            return new Limited(new DeltaInputStream(src, d), size);
        }
        if (id.equals("04") || id.equals("03030103")) return new Limited(new BcjInputStream(src, BcjInputStream.X86), size);
        if (id.equals("05") || id.equals("03030205")) return new Limited(new BcjInputStream(src, BcjInputStream.PPC), size);
        if (id.equals("07") || id.equals("03030501")) return new Limited(new BcjInputStream(src, BcjInputStream.ARM), size);
        if (id.equals("08") || id.equals("03030701")) return new Limited(new BcjInputStream(src, BcjInputStream.ARMT), size);
        if (id.equals("09") || id.equals("03030805")) return new Limited(new BcjInputStream(src, BcjInputStream.SPARC), size);
        if (id.equals("040108")) return new Limited(new InflaterInputStream(src, new Inflater(true), 1 << 15), size);
        if (id.equals("040202")) return new Limited(new BZip2InputStream(src), size);
        if (id.equals("06f10701")) {
            if (password == null) throw new SevenZPasswordException(false);
            return new Limited(new AesInputStream(src, c.props, password), size);
        }
        throw new IOException("The 7z file uses a method this app cannot open (id " + id + ")");
    }

    /** 7z AES-256: key from SHA-256 rounds over salt + password (UTF-16), CBC mode. */
    private static final class AesInputStream extends InputStream {
        private final InputStream in;
        private final Cipher cipher;
        private final byte[] inBuf = new byte[1 << 15];
        private byte[] out = new byte[0];
        private int outPos;
        private int carry;          // bytes at the start of inBuf that are waiting for a full block
        private boolean eof;

        AesInputStream(InputStream in, byte[] props, String password) throws IOException {
            this.in = in;
            if (props.length < 1) throw new IOException("The 7z header is damaged (AES properties)");
            int b0 = props[0] & 0xFF;
            int cycles = b0 & 0x3F;
            byte[] salt = new byte[0];
            byte[] iv = new byte[16];
            if ((b0 & 0xC0) != 0) {
                if (props.length < 2) throw new IOException("The 7z header is damaged (AES properties)");
                int b1 = props[1] & 0xFF;
                int saltSize = ((b0 >> 7) & 1) + (b1 >> 4);
                int ivSize = ((b0 >> 6) & 1) + (b1 & 0x0F);
                if (props.length < 2 + saltSize + ivSize || ivSize > 16) throw new IOException("The 7z header is damaged (AES properties)");
                salt = Arrays.copyOfRange(props, 2, 2 + saltSize);
                System.arraycopy(props, 2 + saltSize, iv, 0, ivSize);
            }
            if (cycles > 24 && cycles != 0x3F) throw new IOException("The 7z file uses a key setting this app cannot open");
            try {
                byte[] pw = password.getBytes("UTF-16LE");
                byte[] key;
                if (cycles == 0x3F) {
                    key = new byte[32];
                    int k = 0;
                    for (int i = 0; i < salt.length && k < 32; i++) key[k++] = salt[i];
                    for (int i = 0; i < pw.length && k < 32; i++) key[k++] = pw[i];
                } else {
                    MessageDigest sha = MessageDigest.getInstance("SHA-256");
                    byte[] counter = new byte[8];
                    long rounds = 1L << cycles;
                    for (long r = 0; r < rounds; r++) {
                        sha.update(salt);
                        sha.update(pw);
                        sha.update(counter);
                        for (int j = 0; j < 8; j++) if (++counter[j] != 0) break;
                    }
                    key = sha.digest();
                }
                cipher = Cipher.getInstance("AES/CBC/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            } catch (GeneralSecurityException e) {
                throw new IOException("AES is not available: " + e.getMessage());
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
            while (outPos >= out.length) {
                if (eof) return -1;
                int r = in.read(inBuf, carry, inBuf.length - carry);
                if (r < 0) {
                    eof = true;
                    if (carry != 0) throw new IOException("The 7z data is damaged (encrypted data is not whole blocks)");
                    return -1;
                }
                int total = carry + r;
                int usable = total & ~15;
                if (usable == 0) {
                    carry = total;
                    continue;
                }
                out = cipher.update(inBuf, 0, usable);
                outPos = 0;
                carry = total - usable;
                if (carry > 0) System.arraycopy(inBuf, usable, inBuf, 0, carry);
                if (out == null) out = new byte[0];
            }
            int n = Math.min(len, out.length - outPos);
            System.arraycopy(out, outPos, b, off, n);
            outPos += n;
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    // ------------------------------------------------------------------ public reading API

    /** All entries of the archive (names, sizes, folders). */
    public SevenZEntry[] getEntries() {
        return entries.clone();
    }

    /** Moves to the next entry. The data of the entry you leave is skipped. Returns null after the last one. */
    public SevenZEntry getNextEntry() throws IOException {
        if (cur != null) {
            byte[] skip = new byte[1 << 14];
            while (curLeft > 0) {
                if (read(skip, 0, skip.length) < 0) break;
            }
        }
        cur = null;
        if (nextIndex >= entries.length) return null;
        SevenZEntry e = entries[nextIndex++];
        cur = e;
        curLeft = 0;
        if (!e.hasStream) return e;
        if (e.folder != openFolder) {
            closeFolder();
            Folder f = main.folders[e.folder];
            try {
                folderIn = folderStream(main, f);
            } catch (SevenZPasswordException pe) {
                throw pe;
            } catch (RuntimeException re) {
                throw new IOException("The 7z file is damaged: " + re);
            }
            openFolder = e.folder;
        }
        curLeft = e.size;
        curCrc = new CRC32();
        if (e.size == 0) finishEntry(e);
        return e;
    }

    private void finishEntry(SevenZEntry e) throws IOException {
        if (e.hasCrc && (int) curCrc.getValue() != e.crc) {
            if (main.folders[e.folder].encrypted()) throw new SevenZPasswordException(true);
            throw new IOException("The 7z data is damaged (CRC does not match) in " + e.name);
        }
    }

    /** Reads data of the current entry. Returns -1 at its end. */
    public int read(byte[] b, int off, int len) throws IOException {
        if (cur == null || curLeft <= 0) return -1;
        if (len == 0) return 0;
        Folder f = main.folders[cur.folder];
        int n;
        try {
            n = folderIn.read(b, off, (int) Math.min((long) len, curLeft));
            if (n < 0) throw new IOException("The 7z data ended early in " + cur.name);
        } catch (SevenZPasswordException pe) {
            throw pe;
        } catch (IOException e) {
            if (f.encrypted()) throw new SevenZPasswordException(true);
            throw e;
        } catch (RuntimeException e) {
            if (f.encrypted()) throw new SevenZPasswordException(true);
            throw new IOException("The 7z data is damaged: " + e);
        }
        curCrc.update(b, off, n);
        curLeft -= n;
        if (curLeft == 0) finishEntry(cur);
        return n;
    }

    private void closeFolder() {
        if (folderIn != null) {
            try {
                folderIn.close();
            } catch (IOException ignored) {
            }
        }
        folderIn = null;
        openFolder = -1;
    }

    @Override
    public void close() throws IOException {
        closeFolder();
        raf.close();
    }
}
