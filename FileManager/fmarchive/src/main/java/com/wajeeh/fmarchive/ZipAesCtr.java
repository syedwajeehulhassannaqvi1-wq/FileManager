package com.wajeeh.fmarchive;

import java.io.IOException;
import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The pieces of WinZip AES encryption (AE-1 / AE-2): PBKDF2-HMAC-SHA1 key making and AES in counter mode with a
 * little-endian counter that starts at 1 (Java's own CTR mode counts the other way round, so it is done here).
 * Written from the public format description. Uses only javax.crypto of the platform.
 */
final class ZipAesCtr {
    private static final int CHUNK = 4096;

    private final Cipher cipher;
    private final byte[] counter = new byte[16];
    private final byte[] ctrBlocks = new byte[CHUNK];
    private final byte[] stream = new byte[CHUNK];
    private int pos = CHUNK;

    ZipAesCtr(byte[] key, int off, int len) throws IOException {
        try {
            cipher = Cipher.getInstance("AES/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, off, len, "AES"));
        } catch (GeneralSecurityException e) {
            throw new IOException("AES is not available on this device: " + e.getMessage());
        }
    }

    /** Encrypts or decrypts (the same thing in counter mode) b[off .. off+n) in place. */
    void crypt(byte[] b, int off, int n) throws IOException {
        for (int i = 0; i < n; i++) {
            if (pos == CHUNK) refill();
            b[off + i] ^= stream[pos++];
        }
    }

    private void refill() throws IOException {
        for (int blk = 0; blk < CHUNK / 16; blk++) {
            for (int j = 0; j < 16; j++) {
                if (++counter[j] != 0) break;
            }
            System.arraycopy(counter, 0, ctrBlocks, blk * 16, 16);
        }
        try {
            cipher.doFinal(ctrBlocks, 0, CHUNK, stream, 0);
        } catch (GeneralSecurityException e) {
            throw new IOException("AES failed: " + e.getMessage());
        }
        pos = 0;
    }

    static Mac hmac(byte[] key, int off, int len) throws IOException {
        try {
            Mac m = Mac.getInstance("HmacSHA1");
            m.init(new SecretKeySpec(key, off, len, "HmacSHA1"));
            return m;
        } catch (GeneralSecurityException e) {
            throw new IOException("HMAC is not available on this device: " + e.getMessage());
        }
    }

    /** PBKDF2 with HMAC-SHA1. The password must not be empty. */
    static byte[] pbkdf2(byte[] password, byte[] salt, int iterations, int dkLen) throws IOException {
        Mac mac = hmac(password, 0, password.length);
        int hLen = 20;
        int blocks = (dkLen + hLen - 1) / hLen;
        byte[] out = new byte[dkLen];
        for (int i = 1; i <= blocks; i++) {
            mac.update(salt);
            mac.update(new byte[]{(byte) (i >>> 24), (byte) (i >>> 16), (byte) (i >>> 8), (byte) i});
            byte[] u = mac.doFinal();
            byte[] t = u.clone();
            for (int j = 1; j < iterations; j++) {
                u = mac.doFinal(u);
                for (int k = 0; k < hLen; k++) t[k] ^= u[k];
            }
            int copy = Math.min(hLen, dkLen - (i - 1) * hLen);
            System.arraycopy(t, 0, out, (i - 1) * hLen, copy);
        }
        return out;
    }

    /** Password as one byte per char (low byte), the way some older programs read it. */
    static byte[] lowBytes(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = (byte) s.charAt(i);
        return b;
    }
}
