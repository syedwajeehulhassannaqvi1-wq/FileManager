package com.wajeeh.fmarchive;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;

/** Numbers and text in the 512 byte header blocks of tar files. */
final class TarFormat {

    private TarFormat() {
    }

    static final int BLOCK = 512;
    static final Charset UTF8 = Charset.forName("UTF-8");
    static final Charset LATIN1 = Charset.forName("ISO-8859-1");

    /** Largest value that fits into an 11 digit octal field. */
    static final long MAX_OCTAL_11 = 077777777777L;

    // ------------------------------------------------------------------ reading

    /**
     * Reads a number field: ASCII octal digits (normal), or the GNU "base 256" form (first byte has the top bit set)
     * that is used for very big values.
     */
    static long parseNumber(byte[] b, int off, int len) throws IOException {
        if (len <= 0) return 0;
        int first = b[off] & 0xFF;
        if ((first & 0x80) != 0) {
            long v;
            if (first == 0xFF) {
                v = -1;   // negative value, two's complement
            } else {
                v = first & 0x7F;
            }
            for (int i = 1; i < len; i++) {
                if (first != 0xFF && v > (Long.MAX_VALUE >> 8)) throw new IOException("A number in the tar header is too big");
                v = (v << 8) | (b[off + i] & 0xFF);
            }
            return v;
        }
        int end = off + len;
        int i = off;
        while (i < end && (b[i] == ' ' || b[i] == 0)) i++;
        long v = 0;
        boolean any = false;
        while (i < end && b[i] >= '0' && b[i] <= '7') {
            if (v > (Long.MAX_VALUE >> 3)) throw new IOException("A number in the tar header is too big");
            v = (v << 3) | (b[i] - '0');
            any = true;
            i++;
        }
        // the number must end with a space or a zero byte (or the end of the field)
        while (i < end) {
            if (b[i] != ' ' && b[i] != 0) throw new IOException("A number in the tar header is not valid");
            i++;
        }
        return any ? v : 0;
    }

    static boolean isAscii(byte[] b, int off, int len) {
        for (int i = off; i < off + len; i++) {
            if ((b[i] & 0x80) != 0) return false;
        }
        return true;
    }

    /** Text up to the first zero byte. UTF-8 when it is valid UTF-8, otherwise every byte is one letter (Latin-1). */
    static String parseName(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return decode(b, off, end - off);
    }

    static String decode(byte[] b, int off, int len) {
        try {
            return UTF8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b, off, len)).toString();
        } catch (CharacterCodingException e) {
            return new String(b, off, len, LATIN1);
        }
    }

    static boolean isZeroBlock(byte[] b) {
        for (int i = 0; i < BLOCK; i++) {
            if (b[i] != 0) return false;
        }
        return true;
    }

    /** The checksum of a header: the sum of all bytes, with the checksum field counted as eight spaces. */
    static boolean checksumOk(byte[] h) throws IOException {
        long stored = parseNumber(h, 148, 8);
        long unsigned = 0;
        long signed = 0;
        for (int i = 0; i < BLOCK; i++) {
            int c = (i >= 148 && i < 156) ? ' ' : (h[i] & 0xFF);
            unsigned += c;
            signed += (byte) c;
        }
        return stored == unsigned || stored == signed;
    }

    // ------------------------------------------------------------------ writing

    /** Writes value as zero padded octal digits followed by a zero byte. */
    static void putOctal(byte[] buf, int off, int len, long value) {
        if (value < 0) throw new IllegalArgumentException("negative number");
        int digits = len - 1;
        for (int i = digits - 1; i >= 0; i--) {
            buf[off + i] = (byte) ('0' + (value & 7));
            value >>>= 3;
        }
        if (value != 0) throw new IllegalArgumentException("number does not fit into the tar header");
        buf[off + digits] = 0;
    }

    static void putBytes(byte[] buf, int off, int len, byte[] src) {
        int n = Math.min(len, src.length);
        System.arraycopy(src, 0, buf, off, n);
    }

    static int utf8Length(String s) {
        return s.getBytes(UTF8).length;
    }
}
