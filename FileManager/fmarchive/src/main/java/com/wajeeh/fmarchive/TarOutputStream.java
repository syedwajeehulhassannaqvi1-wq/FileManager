package com.wajeeh.fmarchive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Writes a tar archive (POSIX ustar with PAX extensions for long names, any letters, big files and exact times).
 * Wrap the target in a GZIPOutputStream to make a .tar.gz.
 *
 * Use: putDirectory(...) for a folder; putFile(name, size, ...) then write exactly "size" bytes then closeEntry()
 * for a file; finish() (or close()) at the end.
 */
public final class TarOutputStream extends OutputStream {

    private final OutputStream out;
    private long entrySize = 0;
    private long written = 0;
    private boolean inEntry = false;
    private boolean finished = false;
    private boolean closed = false;
    private final byte[] zeros = new byte[TarFormat.BLOCK];

    public TarOutputStream(OutputStream out) {
        if (out == null) throw new NullPointerException("out");
        this.out = out;
    }

    /** Adds a folder. name uses "/" between the parts. */
    public void putDirectory(String name, long modifiedMillis, int mode) throws IOException {
        startEntry(name.endsWith("/") ? name : name + "/", '5', 0, modifiedMillis, mode);
        inEntry = false;
    }

    /** Starts a file of exactly "size" bytes. Write the bytes, then call closeEntry(). */
    public void putFile(String name, long size, long modifiedMillis, int mode) throws IOException {
        if (size < 0) throw new IllegalArgumentException("size");
        startEntry(name, '0', size, modifiedMillis, mode);
        entrySize = size;
        written = 0;
        inEntry = true;
    }

    /** Ends the current file. The number of bytes written must be the announced size. */
    public void closeEntry() throws IOException {
        if (!inEntry) return;
        if (written != entrySize) {
            throw new IOException("The file has " + (entrySize - written) + " bytes less than announced");
        }
        long r = entrySize % TarFormat.BLOCK;
        if (r != 0) out.write(zeros, 0, (int) (TarFormat.BLOCK - r));
        inEntry = false;
    }

    // ------------------------------------------------------------------ OutputStream

    @Override
    public void write(int b) throws IOException {
        write(new byte[]{(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        if (!inEntry) throw new IllegalStateException("There is no file open: call putFile first");
        if (off < 0 || len < 0 || len > b.length - off) throw new IndexOutOfBoundsException();
        if (written + len > entrySize) throw new IOException("More bytes than the announced size of the file");
        out.write(b, off, len);
        written += len;
    }

    @Override
    public void flush() throws IOException {
        out.flush();
    }

    /** Writes the end of the archive. */
    public void finish() throws IOException {
        if (finished) return;
        closeEntry();
        out.write(zeros, 0, TarFormat.BLOCK);
        out.write(zeros, 0, TarFormat.BLOCK);
        finished = true;
        out.flush();
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        try {
            if (!finished && !inEntry) finish();
        } finally {
            out.close();
        }
    }

    // ------------------------------------------------------------------ headers

    private void startEntry(String name, char flag, long size, long modifiedMillis, int mode) throws IOException {
        if (finished) throw new IllegalStateException("The archive is already finished");
        if (inEntry) closeEntry();
        if (name == null || name.length() == 0) throw new IllegalArgumentException("name");
        while (name.startsWith("/")) name = name.substring(1);
        byte[] nameBytes = name.getBytes(TarFormat.UTF8);

        ByteArrayOutputStream pax = new ByteArrayOutputStream();
        String prefix = "";
        String base = name;
        boolean ascii = TarFormat.isAscii(nameBytes, 0, nameBytes.length);
        if (!ascii || nameBytes.length > 100) {
            int split = ascii && nameBytes.length <= 255 ? findSplit(name) : -1;
            if (split > 0) {
                prefix = name.substring(0, split);
                base = name.substring(split + 1);
            } else {
                addPax(pax, "path", name);
                base = lossy(name, 100);
            }
        }

        long secs = Math.floorDiv(modifiedMillis, 1000L);
        long millisPart = modifiedMillis - secs * 1000L;
        long headerSecs = secs;
        if (secs < 0 || secs > TarFormat.MAX_OCTAL_11) {
            addPax(pax, "mtime", paxTime(modifiedMillis));
            headerSecs = 0;
        } else if (millisPart != 0) {
            addPax(pax, "mtime", paxTime(modifiedMillis));   // the exact time, with milliseconds
        }
        long headerSize = size;
        if (size > TarFormat.MAX_OCTAL_11) {
            addPax(pax, "size", Long.toString(size));
            headerSize = 0;
        }

        if (pax.size() > 0) {
            byte[] data = pax.toByteArray();
            byte[] ph = new byte[TarFormat.BLOCK];
            fillHeader(ph, "PaxHeader/" + lossy(base, 80), "", 'x', data.length, Math.max(0, Math.min(headerSecs,
                    TarFormat.MAX_OCTAL_11)), 0644);
            out.write(ph);
            out.write(data);
            long r = data.length % TarFormat.BLOCK;
            if (r != 0) out.write(zeros, 0, (int) (TarFormat.BLOCK - r));
        }
        byte[] h = new byte[TarFormat.BLOCK];
        fillHeader(h, base, prefix, flag, headerSize, headerSecs, mode & 07777);
        out.write(h);
    }

    /** Position of the "/" that splits a long name into a prefix (up to 155 bytes) and a name (up to 100 bytes). */
    private static int findSplit(String name) {
        int len = name.length();
        for (int i = Math.min(155, len - 1); i >= 1; i--) {
            if (name.charAt(i) == '/' && len - i - 1 <= 100 && len - i - 1 > 0) return i;
        }
        return -1;
    }

    /** A plain ASCII version of the text, cut to at most max bytes (the end is kept). */
    private static String lossy(String s, int max) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c > 0x7E ? '_' : c);
        }
        String r = sb.toString();
        return r.length() > max ? r.substring(r.length() - max) : r;
    }

    private static String paxTime(long millis) {
        long secs = Math.floorDiv(millis, 1000L);
        long ms = millis - secs * 1000L;
        String frac = Long.toString(1000 + ms).substring(1);   // three digits
        return secs + "." + frac;
    }

    private static void addPax(ByteArrayOutputStream pax, String key, String value) throws IOException {
        byte[] kv = (key + "=" + value + "\n").getBytes(TarFormat.UTF8);
        int len = kv.length + 1;                 // the space
        int digits = Integer.toString(len + 1).length();
        int total = len + digits;
        if (Integer.toString(total).length() != digits) total++;   // the number itself got longer
        pax.write(Integer.toString(total).getBytes(TarFormat.LATIN1));
        pax.write(' ');
        pax.write(kv);
    }

    private static void fillHeader(byte[] h, String name, String prefix, char flag, long size, long mtimeSecs, int mode) {
        TarFormat.putBytes(h, 0, 100, name.getBytes(TarFormat.UTF8));
        TarFormat.putOctal(h, 100, 8, mode);
        TarFormat.putOctal(h, 108, 8, 0);   // user id
        TarFormat.putOctal(h, 116, 8, 0);   // group id
        TarFormat.putOctal(h, 124, 12, size);
        TarFormat.putOctal(h, 136, 12, mtimeSecs);
        for (int i = 148; i < 156; i++) h[i] = ' ';
        h[156] = (byte) flag;
        h[257] = 'u';
        h[258] = 's';
        h[259] = 't';
        h[260] = 'a';
        h[261] = 'r';
        h[262] = 0;
        h[263] = '0';
        h[264] = '0';
        if (prefix.length() > 0) TarFormat.putBytes(h, 345, 155, prefix.getBytes(TarFormat.UTF8));
        long sum = 0;
        for (int i = 0; i < TarFormat.BLOCK; i++) sum += h[i] & 0xFF;
        TarFormat.putOctal(h, 148, 7, sum);   // six digits and a zero byte
        h[155] = ' ';
    }
}
