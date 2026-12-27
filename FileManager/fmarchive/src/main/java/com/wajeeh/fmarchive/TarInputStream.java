package com.wajeeh.fmarchive;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads a tar archive (plain tar; wrap the stream in a GZIPInputStream first for .tar.gz).
 * Understands the old Unix tar, POSIX ustar, GNU tar (long names, big numbers) and PAX (long names, any letters,
 * big sizes, exact times) formats.
 *
 * Use: call getNextEntry(), then read the data of the entry from this stream (read until it returns -1), then call
 * getNextEntry() again. getNextEntry() skips any data that was not read.
 */
public final class TarInputStream extends InputStream {

    private static final int MAX_EXTENDED = 1 << 20;   // a long-name or PAX block is never bigger than 1 MB

    private final InputStream in;
    private final byte[] header = new byte[TarFormat.BLOCK];
    private final Map<String, String> globalPax = new HashMap<String, String>();
    private long remaining = 0;   // data bytes of the current entry that are not read yet
    private long padding = 0;     // zero bytes after the data of the current entry
    private boolean finished = false;
    private boolean closed = false;

    public TarInputStream(InputStream in) {
        if (in == null) throw new NullPointerException("in");
        this.in = in;
    }

    // ------------------------------------------------------------------ entries

    /** Moves to the next entry. Returns null at the end of the archive. */
    public TarEntry getNextEntry() throws IOException {
        if (closed) throw new IOException("The stream is closed");
        skipFully(remaining + padding);
        remaining = 0;
        padding = 0;
        if (finished) return null;

        String longName = null;
        String longLink = null;
        Map<String, String> pax = null;

        while (true) {
            int got = readBlock();
            if (got == 0) {            // the archive ends without the two empty blocks: many programs do that
                finished = true;
                return null;
            }
            if (got < TarFormat.BLOCK) throw new IOException("The tar file is cut off in the middle of a header");
            if (TarFormat.isZeroBlock(header)) {   // an empty block: the end of the archive
                finished = true;
                return null;
            }
            if (!TarFormat.checksumOk(header)) {
                throw new IOException("This is not a tar file, or a header is damaged");
            }
            char flag = (char) (header[156] & 0xFF);
            long size = TarFormat.parseNumber(header, 124, 12);
            if (size < 0) throw new IOException("A size in the tar header is not valid");

            if (flag == 'L' || flag == 'K' || flag == 'x' || flag == 'g') {
                if (size > MAX_EXTENDED) throw new IOException("A header of the tar file is too big");
                byte[] data = readFully((int) size);
                skipFully(padFor(size));
                if (flag == 'L') {
                    longName = TarFormat.parseName(data, 0, data.length);
                } else if (flag == 'K') {
                    longLink = TarFormat.parseName(data, 0, data.length);
                } else if (flag == 'x') {
                    if (pax == null) pax = new HashMap<String, String>();
                    pax.putAll(parsePax(data));
                } else {
                    globalPax.putAll(parsePax(data));
                }
                continue;
            }
            return buildEntry(flag, size, longName, longLink, pax);
        }
    }

    private TarEntry buildEntry(char flag, long size, String longName, String longLink, Map<String, String> pax)
            throws IOException {
        Map<String, String> p = new HashMap<String, String>(globalPax);
        if (pax != null) p.putAll(pax);

        // name
        String name;
        if (p.containsKey("path")) {
            name = p.get("path");
        } else if (longName != null) {
            name = longName;
        } else {
            name = TarFormat.parseName(header, 0, 100);
            boolean posix = header[257] == 'u' && header[258] == 's' && header[259] == 't' && header[260] == 'a'
                    && header[261] == 'r' && header[262] == 0;
            if (posix) {
                String prefix = TarFormat.parseName(header, 345, 155);
                if (prefix.length() > 0) name = prefix + "/" + name;
            }
        }
        String link = p.containsKey("linkpath") ? p.get("linkpath")
                : (longLink != null ? longLink : TarFormat.parseName(header, 157, 100));

        // size from the PAX header wins (needed for files bigger than 8 GB)
        long realSize = size;
        if (p.containsKey("size")) {
            try {
                realSize = Long.parseLong(p.get("size").trim());
            } catch (NumberFormatException e) {
                throw new IOException("A size in the tar header is not valid");
            }
            if (realSize < 0) throw new IOException("A size in the tar header is not valid");
        }

        // time
        long mtime = TarFormat.parseNumber(header, 136, 12) * 1000L;
        if (p.containsKey("mtime")) mtime = parsePaxTime(p.get("mtime"), mtime);

        int mode = (int) (TarFormat.parseNumber(header, 100, 8) & 07777);

        // sparse files are stored in a special way
        boolean sparse = flag == 'S' || p.containsKey("GNU.sparse.major") || p.containsKey("GNU.sparse.map")
                || p.containsKey("GNU.sparse.name");

        int type;
        switch (flag) {
            case '0':
            case 0:
            case '7':
                type = TarEntry.FILE;
                break;
            case '1':
                type = TarEntry.HARDLINK;
                break;
            case '2':
                type = TarEntry.SYMLINK;
                break;
            case '5':
                type = TarEntry.DIRECTORY;
                break;
            default:
                type = TarEntry.OTHER;
                break;
        }
        if (sparse) type = TarEntry.OTHER;
        // old tar programs mark a folder only with a "/" at the end of the name
        if (type == TarEntry.FILE && name.endsWith("/")) type = TarEntry.DIRECTORY;

        long stored = realSize;
        if (type == TarEntry.DIRECTORY || type == TarEntry.SYMLINK || type == TarEntry.HARDLINK) stored = 0;
        if (flag == 'S' && (header[482] != 0)) {
            // old GNU sparse format: extra blocks with the map of the holes follow the header
            while (true) {
                int g = readBlock();
                if (g < TarFormat.BLOCK) throw new IOException("The tar file is cut off in a sparse file header");
                if (header[504] == 0) break;
            }
        }
        remaining = stored;
        padding = padFor(stored);
        boolean hasLink = type == TarEntry.SYMLINK || type == TarEntry.HARDLINK;
        return new TarEntry(name, type, type == TarEntry.FILE || type == TarEntry.OTHER ? stored : 0,
                mtime, mode, hasLink ? link : null, sparse);
    }

    // ------------------------------------------------------------------ data of the current entry

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n < 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (closed) throw new IOException("The stream is closed");
        if (b == null) throw new NullPointerException("b");
        if (off < 0 || len < 0 || len > b.length - off) throw new IndexOutOfBoundsException();
        if (len == 0) return 0;
        if (remaining <= 0) return -1;
        int want = (int) Math.min(len, remaining);
        int n = in.read(b, off, want);
        if (n < 0) throw new IOException("The tar file ends before the end of a file inside it");
        remaining -= n;
        return n;
    }

    @Override
    public int available() throws IOException {
        return (int) Math.min(Integer.MAX_VALUE, remaining);
    }

    @Override
    public long skip(long n) throws IOException {
        if (n <= 0 || remaining <= 0) return 0;
        long want = Math.min(n, remaining);
        long done = skipUpTo(want);
        remaining -= done;
        return done;
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            in.close();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static long padFor(long size) {
        long r = size % TarFormat.BLOCK;
        return r == 0 ? 0 : TarFormat.BLOCK - r;
    }

    /** Reads one block into header. Returns the number of bytes read (0 at a clean end of the file). */
    private int readBlock() throws IOException {
        int total = 0;
        while (total < TarFormat.BLOCK) {
            int n = in.read(header, total, TarFormat.BLOCK - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    private byte[] readFully(int size) throws IOException {
        byte[] data = new byte[size];
        int total = 0;
        while (total < size) {
            int n = in.read(data, total, size - total);
            if (n < 0) throw new IOException("The tar file is cut off in the middle of a header");
            total += n;
        }
        return data;
    }

    private long skipUpTo(long count) throws IOException {
        long done = 0;
        byte[] junk = null;
        while (done < count) {
            long n = in.skip(count - done);
            if (n <= 0) {
                if (junk == null) junk = new byte[8192];
                int r = in.read(junk, 0, (int) Math.min(junk.length, count - done));
                if (r < 0) break;
                n = r;
            }
            done += n;
        }
        return done;
    }

    private void skipFully(long count) throws IOException {
        if (count <= 0) return;
        long done = skipUpTo(count);
        if (done < count) throw new IOException("The tar file ends before the end of a file inside it");
    }

    private static Map<String, String> parsePax(byte[] data) throws IOException {
        Map<String, String> map = new HashMap<String, String>();
        int pos = 0;
        while (pos < data.length) {
            int space = pos;
            while (space < data.length && data[space] != ' ') space++;
            if (space >= data.length) break;
            int len;
            try {
                len = Integer.parseInt(new String(data, pos, space - pos, TarFormat.LATIN1));
            } catch (NumberFormatException e) {
                throw new IOException("A PAX header of the tar file is not valid");
            }
            int end = pos + len;
            if (len <= space - pos + 1 || end > data.length) throw new IOException("A PAX header of the tar file is not valid");
            int eq = space + 1;
            while (eq < end && data[eq] != '=') eq++;
            if (eq >= end) throw new IOException("A PAX header of the tar file is not valid");
            int valueEnd = (data[end - 1] == '\n') ? end - 1 : end;
            String key = TarFormat.decode(data, space + 1, eq - (space + 1));
            String value = TarFormat.decode(data, eq + 1, Math.max(0, valueEnd - (eq + 1)));
            map.put(key, value);
            pos = end;
        }
        return map;
    }

    /** "1700000000.123456789" (seconds with a fraction) to milliseconds. */
    private static long parsePaxTime(String v, long fallback) {
        try {
            String s = v.trim();
            boolean neg = s.startsWith("-");
            if (neg) s = s.substring(1);
            int dot = s.indexOf('.');
            long secs = Long.parseLong(dot < 0 ? s : s.substring(0, dot));
            long millis = 0;
            if (dot >= 0 && dot + 1 < s.length()) {
                String frac = (s.substring(dot + 1) + "000").substring(0, 3);
                millis = Long.parseLong(frac);
            }
            long total = secs * 1000L + millis;
            return neg ? -total : total;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
