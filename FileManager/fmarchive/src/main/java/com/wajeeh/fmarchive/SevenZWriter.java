package com.wajeeh.fmarchive;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Creates 7z archives (LZMA, all files in one solid block, like 7-Zip does by default).
 * Written for this project from the public 7z format description.
 * Use: putEntry(...), write(...) for the data of a file, closeEntry(), ..., finish(), close().
 */
public final class SevenZWriter implements Closeable {

    private static final class Item {
        String name;
        long mtime;
        boolean directory;
        boolean hasStream;
        long size;
        int crc;
    }

    private final RandomAccessFile raf;
    private final LzmaEncoder enc;
    private final List<Item> items = new ArrayList<Item>();
    private Item current;
    private CRC32 crc;
    private long curSize;
    private boolean finished;

    public SevenZWriter(File file) throws IOException {
        this(file, 1 << 22);
    }

    /** @param dictSize size of the LZMA dictionary in bytes (bigger packs better but needs more memory when unpacking) */
    public SevenZWriter(File file, int dictSize) throws IOException {
        this.raf = new RandomAccessFile(file, "rw");
        boolean ok = false;
        try {
            raf.setLength(0);
            raf.write(new byte[32]);   // start header, filled in at the end
            this.enc = new LzmaEncoder(new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    raf.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    raf.write(b, off, len);
                }
            }, dictSize);
            ok = true;
        } finally {
            if (!ok) raf.close();
        }
    }

    /** Starts a folder (directory = true, no data) or a file. Folder names have no slash at the end. */
    public void putEntry(String name, long mtimeMillis, boolean directory) throws IOException {
        if (finished) throw new IOException("The 7z file is already finished");
        if (current != null) closeEntry();
        Item it = new Item();
        it.name = name;
        it.mtime = mtimeMillis;
        it.directory = directory;
        current = it;
        crc = new CRC32();
        curSize = 0;
    }

    public void write(byte[] b, int off, int len) throws IOException {
        if (current == null || current.directory) throw new IOException("No file is open for writing");
        if (len <= 0) return;
        enc.write(b, off, len);
        crc.update(b, off, len);
        curSize += len;
    }

    public void closeEntry() throws IOException {
        if (current == null) return;
        current.size = curSize;
        current.hasStream = !current.directory && curSize > 0;
        current.crc = (int) crc.getValue();
        items.add(current);
        current = null;
    }

    private static void num(ByteArrayOutputStream o, long v) {
        int first = 0;
        int mask = 0x80;
        int i;
        for (i = 0; i < 8; i++) {
            if (v >= 0 && v < (1L << (7 * (i + 1)))) {
                first |= (int) (v >>> (8 * i));
                break;
            }
            first |= mask;
            mask >>>= 1;
        }
        o.write(first);
        for (int k = 0; k < i; k++) o.write((int) (v >>> (8 * k)));
    }

    private static void u32(ByteArrayOutputStream o, int v) {
        for (int i = 0; i < 4; i++) o.write(v >>> (8 * i));
    }

    private static void u64(ByteArrayOutputStream o, long v) {
        for (int i = 0; i < 8; i++) o.write((int) (v >>> (8 * i)));
    }

    private static void bits(ByteArrayOutputStream o, boolean[] v) {
        int cur = 0, mask = 0x80;
        for (boolean x : v) {
            if (x) cur |= mask;
            mask >>>= 1;
            if (mask == 0) {
                o.write(cur);
                cur = 0;
                mask = 0x80;
            }
        }
        if (mask != 0x80) o.write(cur);
    }

    /** Writes the end of the archive (header) and the start header. Call once, after the last entry. */
    public void finish() throws IOException {
        if (finished) return;
        if (current != null) closeEntry();
        finished = true;

        int streams = 0;
        long totalSize = 0;
        for (Item it : items) {
            if (it.hasStream) {
                streams++;
                totalSize += it.size;
            }
        }
        long packSize = 0;
        if (streams > 0) {
            enc.finish();
            packSize = enc.bytesWritten();
        }

        ByteArrayOutputStream h = new ByteArrayOutputStream();
        h.write(0x01);
        if (streams > 0) {
            h.write(0x04);
            h.write(0x06);
            num(h, 0);
            num(h, 1);
            h.write(0x09);
            num(h, packSize);
            h.write(0x00);
            h.write(0x07);
            h.write(0x0B);
            num(h, 1);
            h.write(0);
            num(h, 1);              // one coder
            h.write(0x23);          // 3 id bytes, has properties
            h.write(0x03);
            h.write(0x01);
            h.write(0x01);
            byte[] props = enc.props();
            num(h, props.length);
            h.write(props, 0, props.length);
            h.write(0x0C);
            num(h, totalSize);
            h.write(0x00);
            h.write(0x08);
            h.write(0x0D);
            num(h, streams);
            if (streams > 1) {
                h.write(0x09);
                int seen = 0;
                for (Item it : items) {
                    if (!it.hasStream) continue;
                    if (++seen < streams) num(h, it.size);
                }
            }
            h.write(0x0A);
            h.write(1);
            for (Item it : items) if (it.hasStream) u32(h, it.crc);
            h.write(0x00);
            h.write(0x00);
        }
        if (!items.isEmpty()) {
            int n = items.size();
            h.write(0x05);
            num(h, n);
            boolean anyEmpty = false;
            boolean[] emptyStream = new boolean[n];
            int numEmpty = 0;
            for (int i = 0; i < n; i++) {
                emptyStream[i] = !items.get(i).hasStream;
                if (emptyStream[i]) {
                    anyEmpty = true;
                    numEmpty++;
                }
            }
            if (anyEmpty) {
                ByteArrayOutputStream p = new ByteArrayOutputStream();
                bits(p, emptyStream);
                h.write(0x0E);
                num(h, p.size());
                h.write(p.toByteArray(), 0, p.size());
                boolean[] emptyFile = new boolean[numEmpty];
                boolean anyFile = false;
                int k = 0;
                for (Item it : items) {
                    if (it.hasStream) continue;
                    emptyFile[k++] = !it.directory;
                    if (!it.directory) anyFile = true;
                }
                if (anyFile) {
                    p = new ByteArrayOutputStream();
                    bits(p, emptyFile);
                    h.write(0x0F);
                    num(h, p.size());
                    h.write(p.toByteArray(), 0, p.size());
                }
            }
            ByteArrayOutputStream p = new ByteArrayOutputStream();
            p.write(0);
            for (Item it : items) {
                String nm = it.name;
                for (int i = 0; i < nm.length(); i++) {
                    char c = nm.charAt(i);
                    p.write(c & 0xFF);
                    p.write(c >>> 8);
                }
                p.write(0);
                p.write(0);
            }
            h.write(0x11);
            num(h, p.size());
            h.write(p.toByteArray(), 0, p.size());
            p = new ByteArrayOutputStream();
            p.write(1);   // all defined
            p.write(0);   // not external
            for (Item it : items) u64(p, (it.mtime + 11644473600000L) * 10000L);
            h.write(0x14);
            num(h, p.size());
            h.write(p.toByteArray(), 0, p.size());
            p = new ByteArrayOutputStream();
            p.write(1);   // all defined
            p.write(0);   // not external
            for (Item it : items) {
                // Windows attribute (folder / archive) plus Unix mode in the upper half, like 7-Zip does
                u32(p, it.directory ? (0x10 | 0x8000 | (0755 << 16)) : (0x20 | 0x8000 | (0644 << 16)));
            }
            h.write(0x15);
            num(h, p.size());
            h.write(p.toByteArray(), 0, p.size());
            h.write(0x00);
        }
        h.write(0x00);

        byte[] hb = h.toByteArray();
        CRC32 hc = new CRC32();
        hc.update(hb, 0, hb.length);
        raf.write(hb);

        ByteArrayOutputStream sh = new ByteArrayOutputStream();
        u64(sh, packSize);
        u64(sh, hb.length);
        u32(sh, (int) hc.getValue());
        byte[] start = sh.toByteArray();
        CRC32 sc = new CRC32();
        sc.update(start, 0, start.length);
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write('7');
        all.write('z');
        all.write(0xBC);
        all.write(0xAF);
        all.write(0x27);
        all.write(0x1C);
        all.write(0);
        all.write(4);
        u32(all, (int) sc.getValue());
        all.write(start, 0, start.length);
        raf.seek(0);
        raf.write(all.toByteArray());
    }

    @Override
    public void close() throws IOException {
        raf.close();
    }
}
