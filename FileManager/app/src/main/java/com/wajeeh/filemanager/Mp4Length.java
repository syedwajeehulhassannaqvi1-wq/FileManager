package com.wajeeh.filemanager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Gives a finished MP4 / M4A file an exact length: the time of its last picture and last sound block is
 * shortened (or the last picture held longer) in the file's own tables. No sample is encoded again.
 * No Android classes (tested on a computer).
 */
final class Mp4Length {
    private Mp4Length() {
    }

    private static final class Box {
        String type;
        byte[] data;          // body of a plain box
        List<Box> kids;       // body of a container

        ByteBuffer body() {
            return ByteBuffer.wrap(data);
        }
    }

    private static final String CONTAINERS = " moov trak edts mdia minf stbl ";

    /** delay: silent sound frames in front (made by the encoder) to skip; -1 = unknown, sound is left as it is. */
    static void set(File file, long targetUs, int delay) throws IOException {
        set(file, targetUs, delay, false);
    }

    /**
     * Sound only files. Every sample stays listed, and only the edit list says which part is played, so that
     * a decoder can work out how much silence to drop at the start AND at the end.
     */
    static void setGapless(File file, long targetUs, int delay) throws IOException {
        if (delay < 0) throw new IOException("The encoder silence is not known");
        set(file, targetUs, delay, true);
    }

    private static void set(File file, long targetUs, int delay, boolean gapless) throws IOException {
        RandomAccessFile f = new RandomAccessFile(file, "rw");
        try {
            long at = 0, end = f.length(), moovAt = -1, moovSize = 0;
            while (at + 8 <= end) {
                f.seek(at);
                long size = f.readInt() & 0xffffffffL;
                byte[] t = new byte[4];
                f.readFully(t);
                if (size == 1) size = f.readLong();
                else if (size == 0) size = end - at;
                if (size < 8) throw new IOException("Damaged file");
                if (new String(t, "US-ASCII").equals("moov")) {
                    moovAt = at;
                    moovSize = size;
                }
                at += size;
            }
            if (moovAt < 0 || moovSize > (64 << 20)) throw new IOException("No length table in the file");
            byte[] old = new byte[(int) moovSize];
            f.seek(moovAt);
            f.readFully(old);
            Box moov = parse(ByteBuffer.wrap(old)).get(0);
            patch(moov, targetUs, delay, gapless);
            byte[] fresh = write(moov);
            if (moovAt + moovSize >= end) {
                f.setLength(moovAt);
                f.seek(moovAt);
                f.write(fresh);
            } else {
                // the sound and pictures must not move: the new table goes to the end, the old one is ignored
                f.seek(end);
                f.write(fresh);
                f.seek(moovAt + 4);
                f.write("free".getBytes("US-ASCII"));
            }
        } finally {
            f.close();
        }
    }

    private static List<Box> parse(ByteBuffer b) throws IOException {
        List<Box> out = new ArrayList<Box>();
        while (b.remaining() >= 8) {
            int size = b.getInt();
            byte[] t = new byte[4];
            b.get(t);
            if (size < 8 || size - 8 > b.remaining()) throw new IOException("Damaged length table");
            Box box = new Box();
            box.type = new String(t, "ISO-8859-1");
            byte[] body = new byte[size - 8];
            b.get(body);
            if (CONTAINERS.contains(" " + box.type + " ")) box.kids = parse(ByteBuffer.wrap(body));
            else box.data = body;
            out.add(box);
        }
        return out;
    }

    private static byte[] write(Box box) throws IOException {
        byte[] body = box.data;
        if (box.kids != null) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            for (Box k : box.kids) o.write(write(k));
            body = o.toByteArray();
        }
        return ByteBuffer.allocate(body.length + 8).putInt(body.length + 8)
                .put(box.type.getBytes("ISO-8859-1")).put(body).array();
    }

    private static Box child(Box parent, String type) {
        if (parent != null) {
            for (Box k : parent.kids) if (k.type.equals(type)) return k;
        }
        return null;
    }

    /** mvhd and mdhd have the same start: {time scale, duration}. */
    private static long scale(Box head) {
        return head.body().getInt(head.data[0] == 1 ? 20 : 12) & 0xffffffffL;
    }

    private static void number(Box box, int at, boolean wide, long value) {
        if (wide) box.body().putLong(at, value);
        else box.body().putInt(at, (int) value);
    }

    private static void patch(Box moov, long targetUs, int delay, boolean gapless) throws IOException {
        Box mvhd = child(moov, "mvhd");
        if (mvhd == null) throw new IOException("No movie header");
        long movie = scale(mvhd);
        long before = movie;
        if (gapless && targetUs * movie % 1000000L != 0) {
            // the last part of a split can end between two milliseconds: count this file in microseconds
            movie = 1000000L;
            if (targetUs > 0xf0000000L) throw new IOException("Too long for this file clock");
            mvhd.body().putInt(mvhd.data[0] == 1 ? 20 : 12, (int) movie);
        }
        long longest = 0;
        for (Box trak : moov.kids) {
            if (!trak.type.equals("trak")) continue;
            Box mdia = child(trak, "mdia"), mdhd = child(mdia, "mdhd"), hdlr = child(mdia, "hdlr");
            Box stts = child(child(child(mdia, "minf"), "stbl"), "stts");
            Box tkhd = child(trak, "tkhd"), elst = child(child(trak, "edts"), "elst");
            if (mdhd == null || stts == null || tkhd == null || hdlr == null) continue;
            boolean picture = new String(hdlr.data, 8, 4, "ISO-8859-1").equals("vide");
            long ts = scale(mdhd);
            boolean sound = new String(hdlr.data, 8, 4, "ISO-8859-1").equals("soun");
            if (sound && delay < 0) {   // never cut sound when the silence in front is not known
                Box head = tkhd;
                longest = Math.max(longest, head.data[0] == 1 ? head.body().getLong(28)
                        : head.body().getInt(20) & 0xffffffffL);
                continue;
            }

            // where this track begins (an empty edit) and how much of its start is skipped
            long wait = 0, skip = 0;
            int entry = -1;
            boolean wide = elst != null && elst.data[0] == 1;
            if (elst != null) {
                ByteBuffer e = elst.body();
                int n = e.getInt(4);
                for (int i = 0; i < n; i++) {
                    int p = 8 + i * (wide ? 20 : 12);
                    long dur = wide ? e.getLong(p) : e.getInt(p) & 0xffffffffL;
                    long start = wide ? e.getLong(p + 8) : e.getInt(p + 4);
                    if (start < 0) {
                        dur = dur * movie / before;
                        number(elst, p, wide, dur);
                        wait += dur;
                    }
                    else {
                        skip = start;
                        entry = p;
                    }
                }
            }
            ByteBuffer s = stts.body();
            int runs = s.getInt(4), count = 0;
            long all = 0;
            for (int i = 0; i < runs; i++) {
                count += s.getInt(8 + i * 8);
                all += (long) s.getInt(8 + i * 8) * s.getInt(12 + i * 8);
            }
            if (count <= 0) continue;

            if (sound && ((delay > 0 && skip == 0) || (gapless && entry < 0))) {
                if (entry < 0) {
                    Box edts = new Box();
                    edts.type = "edts";
                    edts.kids = new ArrayList<Box>();
                    elst = new Box();
                    elst.type = "elst";
                    elst.data = ByteBuffer.allocate(20).putInt(0).putInt(1).putInt(0).putInt(0)
                            .putInt(0x10000).array();
                    edts.kids.add(elst);
                    trak.kids.remove(child(trak, "edts"));
                    trak.kids.add(trak.kids.indexOf(tkhd) + 1, edts);
                    wide = false;
                    entry = 8;
                    wait = 0;
                }
                skip = delay;   // the AAC track clock is the sample rate
                number(elst, entry + (wide ? 8 : 4), wide, skip);
            }

            // a finer track clock, so that every millisecond is a whole number of its ticks
            long factor = 1, a = ts, b = 1000;
            while (b != 0) {
                long r = a % b;
                a = b;
                b = r;
            }
            factor = sound ? 1 : 1000 / a;   // a sound track clock stays the sample rate
            long room = Math.max(all, targetUs * ts / 1000000L + ts);
            if (room * factor > 0xffffffffL || ts * factor > Integer.MAX_VALUE) factor = 1;
            if (factor > 1) {
                ts *= factor;
                skip *= factor;
                mdhd.body().putInt(mdhd.data[0] == 1 ? 20 : 12, (int) ts);
                if (entry >= 0) number(elst, entry + (wide ? 8 : 4), wide, skip);
                Box ctts = child(child(child(mdia, "minf"), "stbl"), "ctts");
                if (ctts != null) {
                    ByteBuffer c = ctts.body();
                    for (int i = 0; i < c.getInt(4); i++) {
                        c.putInt(12 + i * 8, (int) (c.getInt(12 + i * 8) * factor));
                    }
                }
            }
            long waitUs = wait * 1000000L / movie;
            long want = skip + Math.round((targetUs - waitUs) * (double) ts / 1000000.0);

            int[] delta = new int[count];
            long total = 0;
            for (int i = 0, k = 0; i < runs; i++) {
                for (int j = s.getInt(8 + i * 8); j > 0; j--) total += delta[k++] = (int) (s.getInt(12 + i * 8) * factor);
            }
            if (gapless && sound) {
                if (total < want) throw new IOException("The encoder made too little sound");
            } else if (total > want) {
                long over = total - want;
                for (int k = count - 1; k >= 0 && over > 0; k--) {
                    long cut = Math.min(over, delta[k] - 1);
                    delta[k] -= (int) cut;
                    over -= cut;
                    total -= cut;
                }
            } else if (picture) {
                delta[count - 1] += (int) (want - total);
                total = want;
            }
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int made = 0;
            for (int i = 0, j; i < count; i = j) {
                for (j = i + 1; j < count && delta[j] == delta[i]; j++) { }
                o.write(ByteBuffer.allocate(8).putInt(j - i).putInt(delta[i]).array());
                made++;
            }
            stts.data = ByteBuffer.allocate(8 + made * 8).putInt(s.getInt(0)).putInt(made)
                    .put(o.toByteArray()).array();

            number(mdhd, mdhd.data[0] == 1 ? 24 : 16, mdhd.data[0] == 1, total);
            long shown = Math.min(Math.round((total - skip) * (double) movie / ts),
                    Math.round(targetUs * (double) movie / 1000000.0) - wait);
            if (entry >= 0) number(elst, entry, wide, shown);
            number(tkhd, tkhd.data[0] == 1 ? 28 : 20, tkhd.data[0] == 1, wait + shown);
            longest = Math.max(longest, wait + shown);
        }
        number(mvhd, mvhd.data[0] == 1 ? 24 : 16, mvhd.data[0] == 1, longest);
    }
}
