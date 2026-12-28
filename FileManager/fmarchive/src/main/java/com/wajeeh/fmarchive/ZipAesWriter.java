package com.wajeeh.fmarchive;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.zip.Deflater;

import javax.crypto.Mac;

/**
 * Creates zip files with a password: WinZip AES-256 (AE-2), the format 7-Zip, WinZip and others open.
 * Files are deflated, then encrypted; folders are plain entries. Names are UTF-8. Many files (zip64 table of
 * contents) are fine; one single file must be smaller than 4 GB. Written from the public format descriptions.
 */
public final class ZipAesWriter implements Closeable {

    private static final long MAX_SIZE = 0xFFFFFFFFL - 1024;
    private static final byte[] AES_EXTRA = {
            0x01, (byte) 0x99, 0x07, 0x00,   // header id 0x9901, 7 bytes
            0x02, 0x00,                      // AE-2
            'A', 'E',                        // vendor
            0x03,                            // AES-256
            0x08, 0x00                       // real method: deflate
    };

    private static final class Cd {
        byte[] name;
        int flags, method, dosTime, needed;
        long csize, usize, lho;
        long extAttr;
        boolean aes;
    }

    private final FileOutputStream fos;
    private final BufferedOutputStream out;
    private final byte[] pw;
    private final SecureRandom random = new SecureRandom();
    private final List<Cd> cds = new ArrayList<Cd>();
    private long pos;
    private boolean finished;

    public ZipAesWriter(File f, String password) throws IOException {
        if (password == null || password.length() == 0) throw new IOException("A password is needed");
        pw = password.getBytes(StandardCharsets.UTF_8);
        fos = new FileOutputStream(f);
        out = new BufferedOutputStream(fos, 65536);
    }

    /** A folder entry. The name uses "/" and may or may not end with "/". */
    public void addDirectory(String name, long time) throws IOException {
        if (!name.endsWith("/")) name = name + "/";
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        Cd c = new Cd();
        c.name = nb;
        c.flags = 0x0800;
        c.method = 0;
        c.needed = 20;
        c.dosTime = dosTime(time);
        c.lho = pos;
        c.extAttr = 0x41ED0010L;
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        w32(h, 0x04034b50L);
        w16(h, 20);
        w16(h, c.flags);
        w16(h, 0);
        w32(h, c.dosTime & 0xFFFFFFFFL);
        w32(h, 0);
        w32(h, 0);
        w32(h, 0);
        w16(h, nb.length);
        w16(h, 0);
        h.write(nb);
        write(h.toByteArray());
        cds.add(c);
    }

    /** A file entry: reads src to its end (not closed here), deflates and encrypts it. */
    public void addFile(String name, long time, InputStream src) throws IOException {
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        Cd c = new Cd();
        c.name = nb;
        c.flags = 0x0801;
        c.method = 99;
        c.needed = 51;
        c.aes = true;
        c.dosTime = dosTime(time);
        c.lho = pos;
        c.extAttr = 0x81A40000L;
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        w32(h, 0x04034b50L);
        w16(h, 51);
        w16(h, c.flags);
        w16(h, 99);
        w32(h, c.dosTime & 0xFFFFFFFFL);
        w32(h, 0);   // CRC: not used in AE-2
        w32(h, 0);   // compressed size, filled in below
        w32(h, 0);   // size, filled in below
        w16(h, nb.length);
        w16(h, AES_EXTRA.length);
        h.write(nb);
        h.write(AES_EXTRA, 0, AES_EXTRA.length);
        write(h.toByteArray());

        byte[] salt = new byte[16];
        random.nextBytes(salt);
        byte[] dk = ZipAesCtr.pbkdf2(pw, salt, 1000, 66);
        write(salt);
        write(new byte[]{dk[64], dk[65]});
        ZipAesCtr ctr = new ZipAesCtr(dk, 0, 32);
        Mac mac = ZipAesCtr.hmac(dk, 32, 32);

        long usize = 0, cdata = 0;
        byte[] inb = new byte[65536];
        byte[] ob = new byte[65536];
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try {
            int n;
            while ((n = src.read(inb)) != -1) {
                if (n == 0) continue;
                usize += n;
                if (usize > MAX_SIZE) throw tooBig();
                def.setInput(inb, 0, n);
                while (!def.needsInput()) {
                    int k = def.deflate(ob);
                    if (k > 0) cdata += emit(ob, k, ctr, mac);
                }
            }
            def.finish();
            while (!def.finished()) {
                int k = def.deflate(ob);
                if (k > 0) cdata += emit(ob, k, ctr, mac);
            }
        } finally {
            def.end();
        }
        byte[] tag = mac.doFinal();
        write(tag, 0, 10);
        long csize = 16 + 2 + cdata + 10;
        if (csize > MAX_SIZE) throw tooBig();
        c.csize = csize;
        c.usize = usize;
        out.flush();
        ByteBuffer pb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        pb.putInt((int) csize);
        pb.putInt((int) usize);
        pb.flip();
        while (pb.hasRemaining()) fos.getChannel().write(pb, c.lho + 18 + (8 - pb.remaining()));
        cds.add(c);
    }

    private static IOException tooBig() {
        return new IOException("A file of 4 GB or more cannot go into a zip with a password");
    }

    private int emit(byte[] ob, int k, ZipAesCtr ctr, Mac mac) throws IOException {
        ctr.crypt(ob, 0, k);
        mac.update(ob, 0, k);
        write(ob, 0, k);
        return k;
    }

    /** Writes the table of contents. Call once, after the last entry. */
    public void finish() throws IOException {
        if (finished) return;
        long cdStart = pos;
        for (Cd c : cds) writeCd(c);
        long cdSize = pos - cdStart;
        int count = cds.size();
        boolean z64 = count >= 0xFFFF || cdStart >= 0xFFFFFFFFL || cdSize >= 0xFFFFFFFFL;
        if (z64) {
            long zpos = pos;
            ByteArrayOutputStream z = new ByteArrayOutputStream();
            w32(z, 0x06064b50L);
            w64(z, 44);
            w16(z, 45);
            w16(z, 45);
            w32(z, 0);
            w32(z, 0);
            w64(z, count);
            w64(z, count);
            w64(z, cdSize);
            w64(z, cdStart);
            w32(z, 0x07064b50L);
            w32(z, 0);
            w64(z, zpos);
            w32(z, 1);
            write(z.toByteArray());
        }
        ByteArrayOutputStream e = new ByteArrayOutputStream();
        w32(e, 0x06054b50L);
        w16(e, 0);
        w16(e, 0);
        w16(e, Math.min(count, 0xFFFF));
        w16(e, Math.min(count, 0xFFFF));
        w32(e, Math.min(cdSize, 0xFFFFFFFFL));
        w32(e, Math.min(cdStart, 0xFFFFFFFFL));
        w16(e, 0);
        write(e.toByteArray());
        out.flush();
        finished = true;
    }

    private void writeCd(Cd c) throws IOException {
        boolean big = c.lho >= 0xFFFFFFFFL;
        int xlen = (c.aes ? AES_EXTRA.length : 0) + (big ? 12 : 0);
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        w32(h, 0x02014b50L);
        w16(h, 0x033F);
        w16(h, c.needed);
        w16(h, c.flags);
        w16(h, c.method);
        w32(h, c.dosTime & 0xFFFFFFFFL);
        w32(h, 0);
        w32(h, c.csize);
        w32(h, c.usize);
        w16(h, c.name.length);
        w16(h, xlen);
        w16(h, 0);
        w16(h, 0);
        w16(h, 0);
        w32(h, c.extAttr);
        w32(h, big ? 0xFFFFFFFFL : c.lho);
        h.write(c.name);
        if (c.aes) h.write(AES_EXTRA, 0, AES_EXTRA.length);
        if (big) {
            w16(h, 0x0001);
            w16(h, 8);
            w64(h, c.lho);
        }
        write(h.toByteArray());
    }

    @Override public void close() throws IOException {
        out.close();
    }

    // ------------------------------------------------------------------ helpers

    private void write(byte[] b) throws IOException {
        write(b, 0, b.length);
    }

    private void write(byte[] b, int off, int len) throws IOException {
        out.write(b, off, len);
        pos += len;
    }

    private static int dosTime(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms <= 0 ? System.currentTimeMillis() : ms);
        int year = c.get(Calendar.YEAR);
        if (year < 1980) return 0x00210000;
        if (year > 2107) year = 2107;
        return ((year - 1980) << 25) | ((c.get(Calendar.MONTH) + 1) << 21) | (c.get(Calendar.DAY_OF_MONTH) << 16)
                | (c.get(Calendar.HOUR_OF_DAY) << 11) | (c.get(Calendar.MINUTE) << 5) | (c.get(Calendar.SECOND) / 2);
    }

    private static void w16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >>> 8) & 0xff);
    }

    private static void w32(ByteArrayOutputStream o, long v) {
        for (int i = 0; i < 4; i++) o.write((int) ((v >>> (8 * i)) & 0xff));
    }

    private static void w64(ByteArrayOutputStream o, long v) {
        for (int i = 0; i < 8; i++) o.write((int) ((v >>> (8 * i)) & 0xff));
    }
}
