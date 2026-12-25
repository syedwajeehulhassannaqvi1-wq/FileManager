package com.wajeeh.fmarchive;

/** CRC-64 (ECMA-182, the one xz uses). */
final class Crc64 {
    private static final long[] TABLE = new long[256];

    static {
        long poly = 0xC96C5795D7870F42L;
        for (int i = 0; i < 256; i++) {
            long c = i;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ poly : c >>> 1;
            TABLE[i] = c;
        }
    }

    private long crc = -1L;

    void update(byte[] b, int off, int len) {
        long c = crc;
        for (int i = 0; i < len; i++) c = TABLE[(int) ((c ^ b[off + i]) & 0xFF)] ^ (c >>> 8);
        crc = c;
    }

    long value() {
        return ~crc;
    }
}
