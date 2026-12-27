package com.wajeeh.fmarchive;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import javax.crypto.Mac;

/**
 * Reads zip files, also password protected ones: WinZip AES (128 / 192 / 256 bit, AE-1 and AE-2) and the old
 * "ZipCrypto" password. Stored and deflated entries, zip64, names in UTF-8 or Latin-1, data descriptors,
 * zips with data in front of them. Written from the public format descriptions (PKWARE APPNOTE, WinZip AES),
 * no code of any other library.
 */
public final class ZipReader implements Closeable {

    /** One item of the zip file. */
    public static final class Entry {
        public String name;
        public long time;              // milliseconds, 0 if unknown
        public boolean directory;
        public boolean encrypted;
        public long compressedSize, size, crc;
        int flags, method, dosTime;
        long headerOffset;
        boolean aes;
        int aesVersion, aesStrength;
    }

    /** The zip uses something this reader cannot do (another packing method, strong encryption). */
    public static final class UnsupportedException extends IOException {
        UnsupportedException(String m) {
            super(m);
        }
    }

    private final File file;
    private final List<Entry> entries = new ArrayList<Entry>();
    private long base;

    public ZipReader(File f) throws IOException {
        file = f;
        readDirectory();
        addUnlisted();
    }

    public List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    public boolean isEncrypted() {
        for (Entry e : entries) if (e.encrypted && !e.directory) return true;
        return false;
    }

    @Override public void close() {
    }

    // ------------------------------------------------------------------ table of contents

    private void readDirectory() throws IOException {
        RandomAccessFile raf = new RandomAccessFile(file, "r");
        try {
            long len = raf.length();
            if (len < 22) throw new IOException("This is not a zip file");
            int max = (int) Math.min(len, 22L + 65535L);
            byte[] buf = new byte[max];
            raf.seek(len - max);
            raf.readFully(buf);
            int p = -1;
            for (int i = max - 22; i >= 0; i--) {
                if (le32(buf, i) == 0x06054b50L) {
                    int cl = le16(buf, i + 20);
                    if (i + 22 + cl <= max) {
                        p = i;
                        break;
                    }
                }
            }
            if (p < 0) throw new IOException("The end of the zip file is missing (damaged?)");
            long eocd = len - max + p;
            long total = le16(buf, p + 10);
            long cdSize = le32(buf, p + 12);
            long cdOff = le32(buf, p + 16);
            boolean z64 = false;
            if (total == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOff == 0xFFFFFFFFL) {
                if (eocd >= 20) {
                    byte[] loc = new byte[20];
                    raf.seek(eocd - 20);
                    raf.readFully(loc);
                    if (le32(loc, 0) == 0x07064b50L) {
                        long zoff = le64(loc, 8);
                        if (zoff >= 0 && zoff + 56 <= len) {
                            byte[] z = new byte[56];
                            raf.seek(zoff);
                            raf.readFully(z);
                            if (le32(z, 0) == 0x06064b50L) {
                                total = le64(z, 32);
                                cdSize = le64(z, 40);
                                cdOff = le64(z, 48);
                                z64 = true;
                            }
                        }
                    }
                }
            }
            base = 0;
            if (!z64) {
                long shift = eocd - cdSize - cdOff;
                if (shift > 0 && !isCdSignature(raf, cdOff, len) && isCdSignature(raf, cdOff + shift, len)) base = shift;
            }
            if (cdOff < 0 || cdOff + base > len) throw new IOException("The zip file is damaged (bad table of contents)");
            if (cdSize == 0) return;
            FileInputStream fis = new FileInputStream(file);
            try {
                fis.getChannel().position(cdOff + base);
                InputStream in = new BufferedInputStream(fis, 65536);
                long consumed = 0;
                byte[] h = new byte[46];
                while (consumed + 46 <= cdSize) {
                    readFully(in, h, 46);
                    if (le32(h, 0) != 0x02014b50L) {
                        if (entries.isEmpty()) throw new IOException("The zip file is damaged (bad table of contents)");
                        break;
                    }
                    int nlen = le16(h, 28), xlen = le16(h, 30), clen = le16(h, 32);
                    byte[] name = new byte[nlen];
                    byte[] extra = new byte[xlen];
                    readFully(in, name, nlen);
                    readFully(in, extra, xlen);
                    skipFully(in, clen);
                    consumed += 46L + nlen + xlen + clen;
                    entries.add(parseEntry(h, name, extra));
                }
            } finally {
                fis.close();
            }
        } finally {
            raf.close();
        }
    }

    /**
     * Walks the file from the start and adds files or folders that are stored in it but are missing from the
     * table of contents (some tools append to a zip and leave an incomplete table).
     */
    private void addUnlisted() throws IOException {
        java.util.Map<Long, Entry> known = new java.util.HashMap<Long, Entry>();
        java.util.Set<String> names = new java.util.HashSet<String>();
        for (Entry e : entries) {
            known.put(e.headerOffset + base, e);
            names.add(e.name);
        }
        RandomAccessFile raf = new RandomAccessFile(file, "r");
        try {
            long len = raf.length(), pos = base;
            byte[] h = new byte[46];
            while (pos >= 0 && pos + 22 <= len) {
                raf.seek(pos);
                raf.readFully(h, 0, (int) Math.min(46, len - pos));
                long sig = le32(h, 0);
                if (sig == 0x04034b50L) {
                    int flags = le16(h, 6), nlen = le16(h, 26), xlen = le16(h, 28);
                    Entry k = known.get(pos);
                    long size = k != null ? k.compressedSize : le32(h, 18);
                    if (k == null) {
                        if ((flags & 9) != 0 || size == 0xFFFFFFFFL) break;   // cannot be read safely
                        byte[] name = new byte[nlen];
                        raf.seek(pos + 30);
                        raf.readFully(name);
                        Entry e = new Entry();
                        e.flags = flags;
                        e.method = le16(h, 8);
                        e.dosTime = (int) le32(h, 10);
                        e.crc = le32(h, 14);
                        e.compressedSize = size;
                        e.size = le32(h, 22);
                        e.headerOffset = pos - base;
                        e.name = decodeName(name, flags);
                        e.directory = e.name.endsWith("/") || e.name.endsWith("\\");
                        e.time = dosToMillis(e.dosTime & 0xFFFFFFFFL);
                        if (names.add(e.name)) entries.add(e);
                    }
                    pos += 30L + nlen + xlen + size;
                    if ((flags & 8) != 0) {   // step over the data descriptor
                        for (int d : new int[]{16, 12, 24, 20}) {
                            if (pos + d + 4 > len) continue;
                            raf.seek(pos + d);
                            int a = raf.read(), b = raf.read();
                            if (a == 'P' && b == 'K') {
                                pos += d;
                                break;
                            }
                        }
                    }
                } else if (sig == 0x02014b50L) {
                    pos += 46L + le16(h, 28) + le16(h, 30) + le16(h, 32);
                } else if (sig == 0x06054b50L) {
                    pos += 22L + le16(h, 20);
                } else if (sig == 0x06064b50L) {
                    pos += 12L + le64(h, 4);
                } else if (sig == 0x07064b50L) {
                    pos += 20;
                } else {
                    break;
                }
            }
        } finally {
            raf.close();
        }
    }

    private static boolean isCdSignature(RandomAccessFile raf, long at, long len) throws IOException {
        if (at < 0 || at + 4 > len) return false;
        byte[] b = new byte[4];
        raf.seek(at);
        raf.readFully(b);
        return le32(b, 0) == 0x02014b50L;
    }

    private Entry parseEntry(byte[] h, byte[] rawName, byte[] extra) throws IOException {
        Entry e = new Entry();
        e.flags = le16(h, 8);
        int rawMethod = le16(h, 10);
        e.dosTime = (int) le32(h, 12);
        e.crc = le32(h, 16);
        e.compressedSize = le32(h, 20);
        e.size = le32(h, 24);
        e.headerOffset = le32(h, 42);
        e.encrypted = (e.flags & 1) != 0;
        e.method = rawMethod;
        String uniName = null;
        int p = 0;
        while (p + 4 <= extra.length) {
            int id = le16(extra, p);
            int sz = le16(extra, p + 2);
            int d = p + 4;
            if (d + sz > extra.length) break;
            if (id == 0x0001) {
                int q = d;
                if (e.size == 0xFFFFFFFFL && q + 8 <= d + sz) { e.size = le64(extra, q); q += 8; }
                if (e.compressedSize == 0xFFFFFFFFL && q + 8 <= d + sz) { e.compressedSize = le64(extra, q); q += 8; }
                if (e.headerOffset == 0xFFFFFFFFL && q + 8 <= d + sz) { e.headerOffset = le64(extra, q); }
            } else if (id == 0x9901 && sz >= 7) {
                e.aes = true;
                e.aesVersion = le16(extra, d);
                e.aesStrength = extra[d + 4] & 0xff;
                e.method = le16(extra, d + 5);
            } else if (id == 0x7075 && sz >= 6 && extra[d] == 1) {
                CRC32 c = new CRC32();
                c.update(rawName, 0, rawName.length);
                if (c.getValue() == le32(extra, d + 1)) {
                    uniName = new String(extra, d + 5, sz - 5, StandardCharsets.UTF_8);
                }
            }
            p = d + sz;
        }
        if (rawMethod == 99 && !e.aes) throw new UnsupportedException("A zip entry has an unknown encryption");
        e.name = uniName != null ? uniName : decodeName(rawName, e.flags);
        e.directory = e.name.endsWith("/") || e.name.endsWith("\\");
        e.time = dosToMillis(e.dosTime & 0xFFFFFFFFL);
        return e;
    }

    private static String decodeName(byte[] raw, int flags) {
        if ((flags & 0x800) != 0) return new String(raw, StandardCharsets.UTF_8);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException x) {
            return new String(raw, StandardCharsets.ISO_8859_1);
        }
    }

    static long dosToMillis(long dos) {
        int sec = (int) ((dos & 0x1f) * 2);
        int min = (int) ((dos >>> 5) & 0x3f);
        int hr = (int) ((dos >>> 11) & 0x1f);
        int day = (int) ((dos >>> 16) & 0x1f);
        int mon = (int) ((dos >>> 21) & 0xf);
        int yr = (int) (((dos >>> 25) & 0x7f) + 1980);
        if (day == 0 || mon == 0 || mon > 12 || hr > 23 || min > 59 || sec > 59) return 0;
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(yr, mon - 1, day, hr, min, sec);
        return c.getTimeInMillis();
    }

    // ------------------------------------------------------------------ reading one entry

    /**
     * Checks the password on the smallest encrypted file of the zip. Throws {@link ZipPasswordException}
     * (wrong = true) if it does not fit. Does nothing if nothing is encrypted.
     */
    public void checkPassword(String password) throws IOException {
        Entry best = null;
        for (Entry e : entries) {
            if (e.encrypted && !e.directory && (best == null || e.compressedSize < best.compressedSize)) best = e;
        }
        if (best == null) return;
        InputStream in = null;
        try {
            in = open(best, password);
            byte[] b = new byte[65536];
            while (in.read(b) != -1) {
                // only reading: the checks happen on the way
            }
        } catch (ZipPasswordException e) {
            throw e;
        } catch (UnsupportedException e) {
            throw e;
        } catch (IOException e) {
            // old-style passwords have no separate check: a wrong one shows as bad data
            if (!best.aes) throw new ZipPasswordException(true);
            throw e;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * Opens the content of one entry. The stream gives the unpacked bytes and checks the CRC (or the AES
     * authentication code) at its end: a damaged entry ends with an IOException. Close it when done.
     */
    public InputStream open(Entry e, String password) throws IOException {
        if (e.directory) return new ByteArrayInputStream(new byte[0]);
        if (e.encrypted && !e.aes && (e.flags & 0x40) != 0) {
            throw new UnsupportedException("This zip uses a kind of encryption that is not supported");
        }
        if (e.method != 0 && e.method != 8) {
            throw new UnsupportedException("Packing method " + e.method + " is not supported (" + e.name + ")");
        }
        if (e.encrypted && (password == null || password.length() == 0)) throw new ZipPasswordException(false);
        FileInputStream fis = new FileInputStream(file);
        boolean ok = false;
        try {
            FileChannel ch = fis.getChannel();
            byte[] lh = new byte[30];
            ch.position(e.headerOffset + base);
            readFully(fis, lh, 30);
            if (le32(lh, 0) != 0x04034b50L) throw new IOException("A file header is damaged: " + e.name);
            long dataStart = e.headerOffset + base + 30 + le16(lh, 26) + le16(lh, 28);
            ch.position(dataStart);
            InputStream raw = new Limited(new BufferedInputStream(fis, 65536), e.compressedSize);
            InputStream data = raw;
            Finisher fin = null;
            if (e.encrypted) {
                if (e.aes) {
                    AesIn a = new AesIn(raw, e, password);
                    data = a;
                    fin = a;
                } else {
                    data = new ZipCryptoIn(raw, e, password);
                }
            }
            Inflater inf = null;
            InputStream plain = data;
            if (e.method == 8) {
                inf = new Inflater(true);
                plain = new InflaterInputStream(new PadIn(data), inf, 65536);
            }
            VerifyIn v = new VerifyIn(plain, data, fin, e, inf);
            ok = true;
            return v;
        } finally {
            if (!ok) fis.close();
        }
    }

    private interface Finisher {
        void finish() throws IOException;
    }

    /** Checks size and CRC (or the AES code) when the end is reached. */
    private static final class VerifyIn extends InputStream {
        private final InputStream in, data;
        private final Finisher fin;
        private final Entry e;
        private final Inflater inf;
        private final CRC32 crc = new CRC32();
        private long count;
        private boolean done;

        VerifyIn(InputStream in, InputStream data, Finisher fin, Entry e, Inflater inf) {
            this.in = in;
            this.data = data;
            this.fin = fin;
            this.e = e;
            this.inf = inf;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : (one[0] & 0xff);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (done) return -1;
            int n = in.read(b, off, len);
            if (n < 0) {
                finish();
                return -1;
            }
            crc.update(b, off, n);
            count += n;
            return n;
        }

        private void finish() throws IOException {
            done = true;
            if (fin != null) fin.finish();
            if (count != e.size) throw new IOException("The size of " + e.name + " does not match (damaged?)");
            boolean skipCrc = e.aes && e.aesVersion == 2;
            if (!skipCrc && crc.getValue() != e.crc) {
                throw new IOException("CRC error in " + e.name + (e.encrypted && !e.aes ? " (wrong password?)" : ""));
            }
        }

        @Override public void close() throws IOException {
            try {
                in.close();
            } finally {
                if (inf != null) inf.end();
            }
        }
    }

    private static final class Limited extends InputStream {
        private final InputStream in;
        private long left;

        Limited(InputStream in, long left) {
            this.in = in;
            this.left = left;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : (one[0] & 0xff);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (left <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }

        @Override public void close() throws IOException {
            in.close();
        }
    }

    /** Raw inflating wants one extra byte after the data on some platforms. */
    private static final class PadIn extends FilterInputStream {
        private boolean padded;

        PadIn(InputStream in) {
            super(in);
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : (one[0] & 0xff);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n < 0 && !padded && len > 0) {
                padded = true;
                b[off] = 0;
                return 1;
            }
            return n;
        }
    }

    // ------------------------------------------------------------------ WinZip AES

    private static final class AesIn extends InputStream implements Finisher {
        private final InputStream in;
        private final ZipAesCtr ctr;
        private final Mac mac;
        private long remaining;
        private boolean verified;

        AesIn(InputStream in, Entry e, String password) throws IOException {
            this.in = in;
            int keyLen;
            if (e.aesStrength == 1) keyLen = 16;
            else if (e.aesStrength == 2) keyLen = 24;
            else if (e.aesStrength == 3) keyLen = 32;
            else throw new UnsupportedException("Unknown AES strength in " + e.name);
            int saltLen = keyLen / 2;
            if (e.compressedSize < saltLen + 2 + 10) throw new IOException("Encrypted entry is damaged: " + e.name);
            byte[] salt = new byte[saltLen];
            byte[] ver = new byte[2];
            readFully(in, salt, saltLen);
            readFully(in, ver, 2);
            remaining = e.compressedSize - saltLen - 2 - 10;
            byte[] utf = password.getBytes(StandardCharsets.UTF_8);
            byte[] low = ZipAesCtr.lowBytes(password);
            byte[][] tries = java.util.Arrays.equals(utf, low) ? new byte[][]{utf} : new byte[][]{utf, low};
            byte[] dk = null;
            for (byte[] pw : tries) {
                byte[] d = ZipAesCtr.pbkdf2(pw, salt, 1000, 2 * keyLen + 2);
                if (d[2 * keyLen] == ver[0] && d[2 * keyLen + 1] == ver[1]) {
                    dk = d;
                    break;
                }
            }
            if (dk == null) throw new ZipPasswordException(true);
            this.ctr = new ZipAesCtr(dk, 0, keyLen);
            this.mac = ZipAesCtr.hmac(dk, keyLen, keyLen);
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : (one[0] & 0xff);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (remaining == 0) {
                verify();
                return -1;
            }
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n < 0) throw new IOException("The encrypted data ends too early (damaged?)");
            mac.update(b, off, n);
            ctr.crypt(b, off, n);
            remaining -= n;
            return n;
        }

        private void verify() throws IOException {
            if (verified) return;
            verified = true;
            byte[] tag = new byte[10];
            readFully(in, tag, 10);
            byte[] calc = mac.doFinal();
            int diff = 0;
            for (int i = 0; i < 10; i++) diff |= tag[i] ^ calc[i];
            if (diff != 0) throw new IOException("The encrypted data is damaged (authentication failed)");
        }

        @Override public void finish() throws IOException {
            byte[] tmp = new byte[8192];
            while (read(tmp, 0, tmp.length) >= 0) {
                // reading to the end checks the authentication code
            }
        }

        @Override public void close() throws IOException {
            in.close();
        }
    }

    // ------------------------------------------------------------------ old "ZipCrypto" password

    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int n = 0; n < 256; n++) {
            int c = n;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ 0xEDB88320 : c >>> 1;
            CRC_TABLE[n] = c;
        }
    }

    private static final class ZipCryptoIn extends InputStream {
        private final InputStream in;
        private long remaining;
        private int k0, k1, k2;

        ZipCryptoIn(InputStream in, Entry e, String password) throws IOException {
            this.in = in;
            if (e.compressedSize < 12) throw new IOException("Encrypted entry is damaged: " + e.name);
            byte[] hdr = new byte[12];
            readFully(in, hdr, 12);
            remaining = e.compressedSize - 12;
            int fromCrc = (int) ((e.crc >>> 24) & 0xff);
            int fromTime = (e.dosTime >>> 8) & 0xff;
            byte[] utf = password.getBytes(StandardCharsets.UTF_8);
            byte[] low = ZipAesCtr.lowBytes(password);
            byte[][] tries = java.util.Arrays.equals(utf, low) ? new byte[][]{utf} : new byte[][]{utf, low};
            boolean ok = false;
            for (byte[] pw : tries) {
                k0 = 0x12345678;
                k1 = 0x23456789;
                k2 = 0x34567890;
                for (byte b : pw) update(b);
                int last = 0;
                for (int i = 0; i < 12; i++) {
                    last = (hdr[i] ^ keyByte()) & 0xff;
                    update((byte) last);
                }
                if (last == fromCrc || last == fromTime) {
                    ok = true;
                    break;
                }
            }
            if (!ok) throw new ZipPasswordException(true);
        }

        private int keyByte() {
            int t = (k2 | 2) & 0xffff;
            return ((t * (t ^ 1)) >>> 8) & 0xff;
        }

        private void update(byte c) {
            k0 = (k0 >>> 8) ^ CRC_TABLE[(k0 ^ c) & 0xff];
            k1 = (k1 + (k0 & 0xff)) * 134775813 + 1;
            k2 = (k2 >>> 8) ^ CRC_TABLE[(k2 ^ (k1 >>> 24)) & 0xff];
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : (one[0] & 0xff);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (remaining <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n <= 0) return n;
            for (int i = off; i < off + n; i++) {
                byte c = (byte) (b[i] ^ keyByte());
                update(c);
                b[i] = c;
            }
            remaining -= n;
            return n;
        }

        @Override public void close() throws IOException {
            in.close();
        }
    }

    // ------------------------------------------------------------------ small helpers

    private static void readFully(InputStream in, byte[] b, int n) throws IOException {
        int got = 0;
        while (got < n) {
            int r = in.read(b, got, n - got);
            if (r < 0) throw new EOFException("The zip file ends too early (damaged?)");
            got += r;
        }
    }

    private static void skipFully(InputStream in, int n) throws IOException {
        byte[] tmp = new byte[Math.min(Math.max(n, 1), 4096)];
        while (n > 0) {
            int r = in.read(tmp, 0, Math.min(tmp.length, n));
            if (r < 0) throw new EOFException("The zip file ends too early (damaged?)");
            n -= r;
        }
    }

    private static int le16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    private static long le32(byte[] b, int o) {
        return (b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8) | ((b[o + 2] & 0xffL) << 16) | ((b[o + 3] & 0xffL) << 24);
    }

    private static long le64(byte[] b, int o) {
        return le32(b, o) | (le32(b, o + 4) << 32);
    }
}
