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
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.zip.Deflater;

/**
 * Creates ordinary zip files (no password). Files are deflated, folders are plain entries, names are UTF-8.
 * Our own CRC-32 and our own writing of the zip structure (local headers, table of contents, zip64 end
 * record for very many files); only the deflate compression itself comes from the Android platform.
 * One single file must be smaller than 4 GB. Written from the public format description; it is the
 * twin of ZipAesWriter, which does the same with a password.
 */
public final class ZipPlainWriter implements Closeable {

    private static final long MAX_SIZE = 0xFFFFFFFFL - 1024;

    private static final class Cd {
        byte[] name;
        int dosTime;
        int method;
        long crc, csize, usize, lho;
        long extAttr;
    }

    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int n = 0; n < 256; n++) {
            int c = n;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ 0xEDB88320 : (c >>> 1);
            CRC_TABLE[n] = c;
        }
    }

    private final FileOutputStream fos;
    private final BufferedOutputStream out;
    private final List<Cd> cds = new ArrayList<Cd>();
    private long pos;
    private boolean finished;

    public ZipPlainWriter(File f) throws IOException {
        fos = new FileOutputStream(f);
        out = new BufferedOutputStream(fos, 65536);
    }

    /** A folder entry. The name uses "/" and may or may not end with "/". */
    public void addDirectory(String name, long time) throws IOException {
        if (!name.endsWith("/")) name = name + "/";
        Cd c = new Cd();
        c.name = name.getBytes(StandardCharsets.UTF_8);
        c.method = 0;
        c.dosTime = dosTime(time);
        c.lho = pos;
        c.extAttr = 0x41ED0010L;
        writeLocalHeader(c);
        cds.add(c);
    }

    /** A file entry: reads src to its end (not closed here) and deflates it. */
    public void addFile(String name, long time, InputStream src) throws IOException {
        Cd c = new Cd();
        c.name = name.getBytes(StandardCharsets.UTF_8);
        c.method = 8;
        c.dosTime = dosTime(time);
        c.lho = pos;
        c.extAttr = 0x81A40000L;
        writeLocalHeader(c);

        int crc = 0xFFFFFFFF;
        long usize = 0, csize = 0;
        byte[] inb = new byte[65536];
        byte[] ob = new byte[65536];
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try {
            int n;
            while ((n = src.read(inb)) != -1) {
                if (n == 0) continue;
                usize += n;
                if (usize > MAX_SIZE) throw tooBig();
                for (int i = 0; i < n; i++) crc = CRC_TABLE[(crc ^ inb[i]) & 0xFF] ^ (crc >>> 8);
                def.setInput(inb, 0, n);
                while (!def.needsInput()) {
                    int k = def.deflate(ob);
                    if (k > 0) {
                        write(ob, 0, k);
                        csize += k;
                    }
                }
            }
            def.finish();
            while (!def.finished()) {
                int k = def.deflate(ob);
                if (k > 0) {
                    write(ob, 0, k);
                    csize += k;
                }
            }
        } finally {
            def.end();
        }
        if (csize > MAX_SIZE) throw tooBig();
        c.crc = (~crc) & 0xFFFFFFFFL;
        c.csize = csize;
        c.usize = usize;
        // go back and fill in the checksum and the two sizes of this entry's header
        out.flush();
        ByteBuffer pb = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        pb.putInt((int) c.crc);
        pb.putInt((int) csize);
        pb.putInt((int) usize);
        pb.flip();
        while (pb.hasRemaining()) fos.getChannel().write(pb, c.lho + 14 + (12 - pb.remaining()));
        cds.add(c);
    }

    private static IOException tooBig() {
        return new IOException("A file of 4 GB or more cannot go into a zip file");
    }

    private void writeLocalHeader(Cd c) throws IOException {
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        w32(h, 0x04034b50L);
        w16(h, 20);
        w16(h, 0x0800);
        w16(h, c.method);
        w32(h, c.dosTime & 0xFFFFFFFFL);
        w32(h, 0);   // CRC, filled in after the data
        w32(h, 0);   // compressed size, filled in after the data
        w32(h, 0);   // size, filled in after the data
        w16(h, c.name.length);
        w16(h, 0);
        h.write(c.name);
        write(h.toByteArray());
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
        int xlen = big ? 12 : 0;
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        w32(h, 0x02014b50L);
        w16(h, 0x033F);
        w16(h, 20);
        w16(h, 0x0800);
        w16(h, c.method);
        w32(h, c.dosTime & 0xFFFFFFFFL);
        w32(h, c.crc);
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
