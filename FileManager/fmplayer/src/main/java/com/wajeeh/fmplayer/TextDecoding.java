package com.wajeeh.fmplayer;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;

/** Turns the bytes of a text file into a String: finds UTF-8 / UTF-16 by itself, and old Arabic / Urdu files too. */
public final class TextDecoding {

    private TextDecoding() {
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** forced: a charset name like "Windows-1256", or "" / null for automatic. A byte order mark always wins. */
    public static String decode(byte[] b, String forced) {
        if (b == null || b.length == 0) return "";
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return new String(b, 3, b.length - 3, UTF8);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16BE"));
        }
        if (forced != null && forced.length() > 0) {
            try {
                return new String(b, Charset.forName(forced));
            } catch (Throwable ignored) {
                // unknown name: automatic
            }
        }
        String u16 = guessUtf16WithoutMark(b);   // before UTF-8: zero bytes are valid UTF-8, but real text files have none
        if (u16 != null) return u16;
        String s = strictUtf8(b);
        if (s != null) return s;
        return new String(b, legacyGuess(b));
    }

    private static String strictUtf8(byte[] b) {
        try {
            return UTF8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** UTF-16 text without a mark has a zero byte in every second place (for English letters). */
    private static String guessUtf16WithoutMark(byte[] b) {
        if (b.length < 8) return null;
        int even = 0, odd = 0, n = Math.min(b.length, 4096);
        for (int i = 0; i < n; i++) {
            if (b[i] == 0) {
                if ((i & 1) == 0) even++;
                else odd++;
            }
        }
        if (odd * 10 >= n * 3 && even * 20 < n) return new String(b, Charset.forName("UTF-16LE"));
        if (even * 10 >= n * 3 && odd * 20 < n) return new String(b, Charset.forName("UTF-16BE"));
        return null;
    }

    /** Windows-1256 (Arabic, Urdu, Persian) when most of the high bytes are Arabic letters there, else Windows-1252. */
    private static Charset legacyGuess(byte[] b) {
        int high = 0, arabic = 0;
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xFF;
            if (v < 0x80) continue;
            high++;
            if ((v >= 0xC1 && v <= 0xD6) || (v >= 0xD8 && v <= 0xDF) || v == 0xE1 || (v >= 0xE3 && v <= 0xE6)
                    || v == 0xEC || v == 0xED) {
                arabic++;
            }
        }
        try {
            if (high > 0 && arabic * 2 >= high) return Charset.forName("windows-1256");
            return Charset.forName("windows-1252");
        } catch (Throwable t) {
            return Charset.forName("ISO-8859-1");
        }
    }
}
