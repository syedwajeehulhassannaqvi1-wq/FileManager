package com.wajeeh.fmpdf;

/** A PDF string: bytes (the meaning depends on where it is used). */
public final class PdfString {
    public final byte[] bytes;

    public PdfString(byte[] bytes) {
        this.bytes = bytes;
    }

    /** Text of a string that is used as normal text: UTF-16 with a mark, UTF-8 with a mark, or Latin-1. */
    public String asText() {
        try {
            if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
                return new String(bytes, 2, bytes.length - 2, "UTF-16BE");
            }
            if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
                return new String(bytes, 3, bytes.length - 3, "UTF-8");
            }
            return new String(bytes, "ISO-8859-1");
        } catch (java.io.UnsupportedEncodingException e) {
            return "";
        }
    }
}
