package com.wajeeh.fmengine;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.Closeable;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Reads the chapter list of a video or audio book. Our own reader (no library), for the two big families:
 *
 *  - MP4 / M4V / M4B / MOV: the "chpl" list (Nero style) and the QuickTime chapter text track.
 *  - Matroska / WebM (MKV): the Chapters element.
 *
 * The file is only read, never changed. If a file has no chapters, or the format is not known, the list is empty.
 */
public final class FmChapters {

    public static final class Chapter {
        public final long startMs;
        public final String title;

        Chapter(long startMs, String title) {
            this.startMs = startMs;
            this.title = title;
        }
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private FmChapters() {
    }

    /** uri / path: the file that is playing (path is used when it is not null). Never throws. */
    public static List<Chapter> read(Context app, Uri uri, String path) {
        Src src = null;
        try {
            src = Src.open(app, uri, path);
            if (src == null) return Collections.emptyList();
            byte[] head = src.read(0, 12);
            List<Chapter> r = null;
            if (head != null && head.length >= 8 && isIsoType(head)) {
                r = readIso(src);
            } else if (head != null && head.length >= 4 && (head[0] & 0xFF) == 0x1A && (head[1] & 0xFF) == 0x45
                    && (head[2] & 0xFF) == 0xDF && (head[3] & 0xFF) == 0xA3) {
                r = readMatroska(src);
            }
            return clean(r);
        } catch (Throwable t) {
            return Collections.emptyList();
        } finally {
            if (src != null) src.close();
        }
    }

    // ------------------------------------------------------------------ random access source

    private static final class Src {
        private final FileChannel ch;
        private final Closeable[] toClose;

        private Src(FileChannel ch, Closeable... toClose) {
            this.ch = ch;
            this.toClose = toClose;
        }

        static Src open(Context c, Uri u, String path) throws IOException {
            if (path != null) {
                RandomAccessFile f = new RandomAccessFile(path, "r");
                return new Src(f.getChannel(), f);
            }
            if (u == null) return null;
            ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(u, "r");
            if (pfd == null) return null;
            FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
            return new Src(in.getChannel(), in, pfd);
        }

        long size() throws IOException {
            return ch.size();
        }

        /** Up to len bytes from pos (fewer at the end of the file), or null for a bad request. */
        byte[] read(long pos, int len) throws IOException {
            if (pos < 0 || len < 0) return null;
            ByteBuffer b = ByteBuffer.allocate(len);
            int got = 0;
            while (got < len) {
                int n = ch.read(b, pos + got);
                if (n < 0) break;
                got += n;
            }
            return got == len ? b.array() : Arrays.copyOf(b.array(), got);
        }

        void close() {
            if (toClose == null) return;
            for (Closeable c : toClose) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                    // already closed
                }
            }
        }
    }

    // ------------------------------------------------------------------ small helpers

    private static long u8(byte[] d, int p) {
        return d[p] & 0xFFL;
    }

    private static long u16(byte[] d, int p) {
        return ((d[p] & 0xFFL) << 8) | (d[p + 1] & 0xFFL);
    }

    private static long u32(byte[] d, int p) {
        return ((d[p] & 0xFFL) << 24) | ((d[p + 1] & 0xFFL) << 16) | ((d[p + 2] & 0xFFL) << 8) | (d[p + 3] & 0xFFL);
    }

    private static long u64(byte[] d, int p) {
        return (u32(d, p) << 32) | u32(d, p + 4);
    }

    private static String type4(byte[] d, int p) {
        return new String(d, p, 4, Charset.forName("ISO-8859-1"));
    }

    private static List<Chapter> clean(List<Chapter> in) {
        if (in == null || in.isEmpty()) return Collections.emptyList();
        List<Chapter> l = new ArrayList<Chapter>(in);
        Collections.sort(l, new Comparator<Chapter>() {
            @Override public int compare(Chapter a, Chapter b) {
                return a.startMs < b.startMs ? -1 : (a.startMs == b.startMs ? 0 : 1);
            }
        });
        List<Chapter> out = new ArrayList<Chapter>();
        long last = -1;
        for (Chapter c : l) {
            if (c.startMs < 0 || c.startMs == last) continue;
            last = c.startMs;
            String t = c.title == null ? "" : c.title.trim();
            if (t.length() == 0) t = "Chapter " + (out.size() + 1);
            out.add(new Chapter(c.startMs, t));
        }
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------------ MP4 / MOV / M4B

    private static boolean isIsoType(byte[] h) {
        String t = type4(h, 4);
        return t.equals("ftyp") || t.equals("moov") || t.equals("mdat") || t.equals("wide")
                || t.equals("free") || t.equals("skip") || t.equals("pnot");
    }

    private static final class Box {
        final String type;
        final int start;   // first byte after the box header
        final int end;     // first byte after the box

        Box(String type, int start, int end) {
            this.type = type;
            this.start = start;
            this.end = end;
        }
    }

    private static List<Box> children(byte[] d, int from, int to) {
        List<Box> list = new ArrayList<Box>();
        int p = from;
        while (p + 8 <= to) {
            long len = u32(d, p);
            String t = type4(d, p + 4);
            int hdr = 8;
            if (len == 1) {
                if (p + 16 > to) break;
                len = u64(d, p + 8);
                hdr = 16;
            } else if (len == 0) {
                len = to - p;
            }
            if (len < hdr || p + len > to) break;
            list.add(new Box(t, p + hdr, (int) (p + len)));
            p += (int) len;
        }
        return list;
    }

    private static Box find(List<Box> l, String t) {
        for (Box b : l) if (b.type.equals(t)) return b;
        return null;
    }

    private static List<Chapter> readIso(Src s) throws IOException {
        long size = s.size();
        long pos = 0;
        int guard = 0;
        while (pos + 8 <= size && guard++ < 100000) {
            byte[] h = s.read(pos, 16);
            if (h == null || h.length < 8) break;
            long len = u32(h, 0);
            String type = type4(h, 4);
            int hdr = 8;
            if (len == 1) {
                if (h.length < 16) break;
                len = u64(h, 8);
                hdr = 16;
            } else if (len == 0) {
                len = size - pos;
            }
            if (len < hdr) break;
            if (type.equals("moov")) {
                if (len - hdr > 96L * 1024 * 1024) return null;
                byte[] moov = s.read(pos + hdr, (int) (len - hdr));
                return moov == null ? null : parseMoov(s, moov);
            }
            pos += len;
        }
        return null;
    }

    private static List<Chapter> parseMoov(Src s, byte[] d) throws IOException {
        List<Box> kids = children(d, 0, d.length);
        // 1. the Nero "chpl" list inside udta
        Box udta = find(kids, "udta");
        if (udta != null) {
            Box chpl = find(children(d, udta.start, udta.end), "chpl");
            if (chpl != null) {
                List<Chapter> r = parseChpl(d, chpl);
                if (r != null && !r.isEmpty()) return r;
            }
        }
        // 2. the QuickTime chapter track: a track that another track points to with "tref / chap"
        long chapId = -1;
        for (Box b : kids) {
            if (!b.type.equals("trak")) continue;
            Box tref = find(children(d, b.start, b.end), "tref");
            if (tref == null) continue;
            Box chap = find(children(d, tref.start, tref.end), "chap");
            if (chap != null && chap.end - chap.start >= 4) {
                chapId = u32(d, chap.start);
                break;
            }
        }
        if (chapId < 0) return null;
        for (Box b : kids) {
            if (!b.type.equals("trak")) continue;
            List<Box> tk = children(d, b.start, b.end);
            Box tkhd = find(tk, "tkhd");
            if (tkhd == null || tkhd.end - tkhd.start < 24) continue;
            int version = (int) u8(d, tkhd.start);
            int idPos = tkhd.start + (version == 1 ? 20 : 12);
            if (idPos + 4 > tkhd.end || u32(d, idPos) != chapId) continue;
            return parseTextTrack(s, d, tk);
        }
        return null;
    }

    private static List<Chapter> parseChpl(byte[] d, Box b) {
        int p = b.start;
        if (p + 5 > b.end) return null;
        int version = (int) u8(d, p);
        p += 4;                      // version and flags
        if (version == 1) p += 4;    // reserved
        if (p >= b.end) return null;
        int count = (int) u8(d, p++);
        List<Chapter> out = new ArrayList<Chapter>();
        for (int i = 0; i < count && p + 9 <= b.end; i++) {
            long start100ns = u64(d, p);
            p += 8;
            int len = (int) u8(d, p++);
            if (p + len > b.end) break;
            out.add(new Chapter(start100ns / 10000L, new String(d, p, len, UTF8)));
            p += len;
        }
        return out;
    }

    private static List<Chapter> parseTextTrack(Src s, byte[] d, List<Box> trak) throws IOException {
        Box mdia = find(trak, "mdia");
        if (mdia == null) return null;
        List<Box> md = children(d, mdia.start, mdia.end);
        Box mdhd = find(md, "mdhd");
        Box minf = find(md, "minf");
        if (mdhd == null || minf == null) return null;
        int mv = (int) u8(d, mdhd.start);
        int tsPos = mdhd.start + (mv == 1 ? 20 : 12);
        if (tsPos + 4 > mdhd.end) return null;
        long timescale = u32(d, tsPos);
        if (timescale <= 0) return null;
        Box stblBox = find(children(d, minf.start, minf.end), "stbl");
        if (stblBox == null) return null;
        List<Box> st = children(d, stblBox.start, stblBox.end);
        Box stts = find(st, "stts"), stsz = find(st, "stsz"), stsc = find(st, "stsc");
        Box stco = find(st, "stco"), co64 = find(st, "co64");
        if (stts == null || stsz == null || stsc == null || (stco == null && co64 == null)) return null;

        // sample sizes
        int fixed = (int) u32(d, stsz.start + 4);
        int n = (int) Math.min(u32(d, stsz.start + 8), 100000);
        int[] sizes = new int[n];
        for (int i = 0; i < n; i++) {
            sizes[i] = fixed != 0 ? fixed : (int) u32(d, stsz.start + 12 + i * 4);
        }
        // sample start times
        long[] times = new long[n];
        int entries = (int) u32(d, stts.start + 4);
        int idx = 0;
        long t = 0;
        for (int e = 0; e < entries && idx < n; e++) {
            long cnt = u32(d, stts.start + 8 + e * 8);
            long delta = u32(d, stts.start + 12 + e * 8);
            for (long k = 0; k < cnt && idx < n; k++) {
                times[idx++] = t * 1000L / timescale;
                t += delta;
            }
        }
        // sample places in the file: chunks hold several samples each
        int chunkCount = (int) (stco != null ? u32(d, stco.start + 4) : u32(d, co64.start + 4));
        int runs = (int) u32(d, stsc.start + 4);
        long[] offsets = new long[n];
        int sample = 0;
        for (int c = 0; c < chunkCount && sample < n; c++) {
            long chunkOff = stco != null ? u32(d, stco.start + 8 + c * 4) : u64(d, co64.start + 8 + c * 8);
            int perChunk = 1;
            for (int r = 0; r < runs; r++) {
                long first = u32(d, stsc.start + 8 + r * 12);
                if (first <= c + 1) perChunk = (int) u32(d, stsc.start + 12 + r * 12);
                else break;
            }
            long off = chunkOff;
            for (int k = 0; k < perChunk && sample < n; k++) {
                offsets[sample] = off;
                off += sizes[sample];
                sample++;
            }
        }
        List<Chapter> out = new ArrayList<Chapter>();
        for (int i = 0; i < sample; i++) {
            if (sizes[i] < 2 || sizes[i] > 4096) continue;
            byte[] b = s.read(offsets[i], sizes[i]);
            if (b == null || b.length < 2) continue;
            int tl = (int) Math.min(u16(b, 0), b.length - 2);
            out.add(new Chapter(times[i], decodeTitle(b, 2, tl)));
        }
        return out;
    }

    private static String decodeTitle(byte[] b, int off, int len) {
        if (len >= 2 && (b[off] & 0xFF) == 0xFE && (b[off + 1] & 0xFF) == 0xFF) {
            return new String(b, off + 2, len - 2, Charset.forName("UTF-16BE"));
        }
        if (len >= 2 && (b[off] & 0xFF) == 0xFF && (b[off + 1] & 0xFF) == 0xFE) {
            return new String(b, off + 2, len - 2, Charset.forName("UTF-16LE"));
        }
        return new String(b, off, len, UTF8);
    }

    // ------------------------------------------------------------------ Matroska / WebM

    /** Length of an EBML number from its first byte, or 0 if it is not valid. */
    private static int vlen(byte b) {
        int n = Integer.numberOfLeadingZeros(b & 0xFF) - 24 + 1;
        return n >= 1 && n <= 8 ? n : 0;
    }

    private static List<Chapter> readMatroska(Src s) throws IOException {
        long size = s.size();
        long pos = 0;
        long segStart = -1, segEnd = size;
        int guard = 0;
        // top level: skip the EBML header, find the Segment
        while (pos < size && guard++ < 64) {
            long[] e = element(s, pos);
            if (e == null) return null;
            if (e[0] == 0x18538067L) {
                segStart = e[3];
                segEnd = e[2] < 0 ? size : Math.min(size, e[3] + e[2]);
                break;
            }
            if (e[2] < 0) return null;
            pos = e[3] + e[2];
        }
        if (segStart < 0) return null;
        // inside the Segment: jump over the big Clusters until the Chapters element
        pos = segStart;
        guard = 0;
        while (pos < segEnd && guard++ < 300000) {
            long[] e = element(s, pos);
            if (e == null) return null;
            if (e[0] == 0x1043A770L) {
                if (e[2] < 0 || e[2] > 4L * 1024 * 1024) return null;
                byte[] d = s.read(e[3], (int) e[2]);
                if (d == null) return null;
                List<Chapter> out = new ArrayList<Chapter>();
                mkvWalk(d, 0, d.length, out);
                return out;
            }
            if (e[2] < 0) return null;   // a part of unknown length cannot be jumped over
            pos = e[3] + e[2];
        }
        return null;
    }

    /** Reads an element header at pos: { id, header length, data size (-1 if unknown), data start }. */
    private static long[] element(Src s, long pos) throws IOException {
        byte[] b = s.read(pos, 16);
        if (b == null || b.length < 2) return null;
        int idLen = vlen(b[0]);
        if (idLen == 0 || idLen > 4 || idLen >= b.length) return null;
        long id = 0;
        for (int i = 0; i < idLen; i++) id = (id << 8) | (b[i] & 0xFF);
        int szLen = vlen(b[idLen]);
        if (szLen == 0 || idLen + szLen > b.length) return null;
        long sz = (b[idLen] & 0xFF) & (0xFF >> szLen);
        boolean allOnes = sz == (0xFF >> szLen);
        for (int i = 1; i < szLen; i++) {
            int v = b[idLen + i] & 0xFF;
            sz = (sz << 8) | v;
            if (v != 0xFF) allOnes = false;
        }
        return new long[]{id, idLen + szLen, allOnes ? -1 : sz, pos + idLen + szLen};
    }

    private static void mkvWalk(byte[] d, int from, int to, List<Chapter> out) {
        int p = from;
        while (p < to) {
            int idLen = vlen(d[p]);
            if (idLen == 0 || idLen > 4 || p + idLen >= to) return;
            long id = 0;
            for (int i = 0; i < idLen; i++) id = (id << 8) | (d[p + i] & 0xFF);
            int q = p + idLen;
            int szLen = vlen(d[q]);
            if (szLen == 0 || q + szLen > to) return;
            long sz = (d[q] & 0xFF) & (0xFF >> szLen);
            for (int i = 1; i < szLen; i++) sz = (sz << 8) | (d[q + i] & 0xFF);
            int body = q + szLen;
            int end = (int) Math.min((long) to, body + sz);
            if (id == 0x45B9L) {                    // EditionEntry: only the first edition is used
                if (out.isEmpty()) mkvWalk(d, body, end, out);
            } else if (id == 0xB6L) {               // ChapterAtom
                mkvAtom(d, body, end, out);
            }
            p = end;
        }
    }

    private static void mkvAtom(byte[] d, int from, int to, List<Chapter> out) {
        long startNs = -1;
        boolean hidden = false, enabled = true;
        String title = null;
        List<int[]> nested = new ArrayList<int[]>();
        int p = from;
        while (p < to) {
            int idLen = vlen(d[p]);
            if (idLen == 0 || idLen > 4 || p + idLen >= to) break;
            long id = 0;
            for (int i = 0; i < idLen; i++) id = (id << 8) | (d[p + i] & 0xFF);
            int q = p + idLen;
            int szLen = vlen(d[q]);
            if (szLen == 0 || q + szLen > to) break;
            long sz = (d[q] & 0xFF) & (0xFF >> szLen);
            for (int i = 1; i < szLen; i++) sz = (sz << 8) | (d[q + i] & 0xFF);
            int body = q + szLen;
            int end = (int) Math.min((long) to, body + sz);
            if (id == 0x91L) startNs = uint(d, body, end);
            else if (id == 0x98L) hidden = uint(d, body, end) != 0;
            else if (id == 0x4598L) enabled = uint(d, body, end) != 0;
            else if (id == 0x80L && title == null) title = mkvDisplay(d, body, end);
            else if (id == 0xB6L) nested.add(new int[]{body, end});
            p = end;
        }
        if (startNs >= 0 && !hidden && enabled) out.add(new Chapter(startNs / 1000000L, title));
        for (int[] n : nested) mkvAtom(d, n[0], n[1], out);
    }

    private static String mkvDisplay(byte[] d, int from, int to) {
        int p = from;
        while (p < to) {
            int idLen = vlen(d[p]);
            if (idLen == 0 || idLen > 4 || p + idLen >= to) return null;
            long id = 0;
            for (int i = 0; i < idLen; i++) id = (id << 8) | (d[p + i] & 0xFF);
            int q = p + idLen;
            int szLen = vlen(d[q]);
            if (szLen == 0 || q + szLen > to) return null;
            long sz = (d[q] & 0xFF) & (0xFF >> szLen);
            for (int i = 1; i < szLen; i++) sz = (sz << 8) | (d[q + i] & 0xFF);
            int body = q + szLen;
            int end = (int) Math.min((long) to, body + sz);
            if (id == 0x85L) return new String(d, body, end - body, UTF8);
            p = end;
        }
        return null;
    }

    private static long uint(byte[] d, int from, int to) {
        long v = 0;
        for (int i = from; i < to && i < from + 8; i++) v = (v << 8) | (d[i] & 0xFF);
        return v;
    }
}
