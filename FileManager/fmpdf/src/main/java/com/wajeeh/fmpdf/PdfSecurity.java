package com.wajeeh.fmpdf;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The "Standard" security handler of PDF: passwords and encryption with RC4 (40 and 128 bit), AES-128 and AES-256.
 * Written from the PDF specification. Only the hashes and AES of the Java / Android platform are used.
 */
final class PdfSecurity {

    private static final byte[] PAD = {
            0x28, (byte) 0xBF, 0x4E, 0x5E, 0x4E, 0x75, (byte) 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, (byte) 0xFF, (byte) 0xFA, 0x01, 0x08,
            0x2E, 0x2E, 0x00, (byte) 0xB6, (byte) 0xD0, 0x68, 0x3E, (byte) 0x80, 0x2F, 0x0C, (byte) 0xA9, (byte) 0xFE, 0x64, 0x53, 0x69, 0x7A};

    private static final int NONE = 0, RC4 = 1, AESV2 = 2, AESV3 = 3;

    private byte[] fileKey;
    private int stmMethod = RC4, strMethod = RC4;
    private boolean encryptMetadata = true;

    boolean encryptMetadata() {
        return encryptMetadata;
    }

    // ------------------------------------------------------------------ opening

    /** enc: the /Encrypt dictionary with all references resolved. Throws PdfPasswordException for a wrong password. */
    static PdfSecurity open(PdfDict enc, byte[] id0, String password, PdfDocument doc) throws PdfException {
        Object filter = doc.resolve(enc.get("Filter"));
        if (filter instanceof PdfName && !((PdfName) filter).value.equals("Standard")) {
            throw new PdfException("This PDF uses a security method that is not supported: " + filter);
        }
        int v = doc.intValue(enc.get("V"), 0);
        int r = doc.intValue(enc.get("R"), 2);
        byte[] o = bytesOf(doc.resolve(enc.get("O")));
        byte[] u = bytesOf(doc.resolve(enc.get("U")));
        int p = (int) doc.longValue(enc.get("P"), 0);
        int lengthBits = doc.intValue(enc.get("Length"), 40);
        PdfSecurity s = new PdfSecurity();
        Object em = doc.resolve(enc.get("EncryptMetadata"));
        if (em instanceof Boolean) s.encryptMetadata = (Boolean) em;
        if (v == 4 || v == 5) {
            PdfDict cf = doc.asDict(enc.get("CF"));
            s.stmMethod = method(doc, cf, doc.nameValue(enc.get("StmF"), "Identity"));
            s.strMethod = method(doc, cf, doc.nameValue(enc.get("StrF"), "Identity"));
        }
        try {
            if (r >= 5) {
                if (v != 5) throw new PdfException("This PDF uses a security method that is not supported");
                byte[] oe = bytesOf(doc.resolve(enc.get("OE")));
                byte[] ue = bytesOf(doc.resolve(enc.get("UE")));
                s.fileKey = openR5R6(r, password, o, u, oe, ue);
                if (s.stmMethod == RC4) s.stmMethod = AESV3;
                if (s.strMethod == RC4) s.strMethod = AESV3;
            } else {
                int keyLen;
                if (v == 1) keyLen = 5;
                else if (v == 4) keyLen = 16;
                else keyLen = Math.max(5, Math.min(16, lengthBits / 8));
                if (r == 2) keyLen = 5;
                byte[] pw = latin1(password);
                byte[] key = userKey(pw, o, p, id0, r, keyLen, s.encryptMetadata);
                if (!checkUser(key, u, id0, r)) {
                    // maybe it is the owner password: it gives the user password
                    byte[] userPw = userPasswordFromOwner(pw, o, r, keyLen);
                    key = userKey(userPw, o, p, id0, r, keyLen, s.encryptMetadata);
                    if (!checkUser(key, u, id0, r)) throw new PdfPasswordException("Wrong password");
                }
                s.fileKey = key;
            }
        } catch (PdfException e) {
            throw e;
        } catch (Exception e) {
            throw new PdfException("The security data of this PDF could not be used: " + e);
        }
        return s;
    }

    private static int method(PdfDocument doc, PdfDict cf, String name) {
        if (name.equals("Identity") || cf == null) return NONE;
        PdfDict f = doc.asDict(cf.get(name));
        if (f == null) return NONE;
        String cfm = doc.nameValue(f.get("CFM"), "None");
        if (cfm.equals("V2")) return RC4;
        if (cfm.equals("AESV2")) return AESV2;
        if (cfm.equals("AESV3")) return AESV3;
        return NONE;
    }

    private static byte[] bytesOf(Object o) {
        return o instanceof PdfString ? ((PdfString) o).bytes : new byte[0];
    }

    private static byte[] latin1(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = (byte) s.charAt(i);
        return b;
    }

    // ------------------------------------------------------------------ R2 to R4

    private static byte[] padded(byte[] pw) {
        byte[] r = new byte[32];
        int n = Math.min(32, pw.length);
        System.arraycopy(pw, 0, r, 0, n);
        System.arraycopy(PAD, 0, r, n, 32 - n);
        return r;
    }

    private static byte[] md5(byte[]... parts) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        for (byte[] p : parts) md.update(p);
        return md.digest();
    }

    /** Algorithm 2: the file key from the user password. */
    private static byte[] userKey(byte[] pw, byte[] o, int p, byte[] id0, int r, int keyLen, boolean encMeta) throws Exception {
        byte[] pbytes = {(byte) p, (byte) (p >> 8), (byte) (p >> 16), (byte) (p >> 24)};
        MessageDigest md = MessageDigest.getInstance("MD5");
        md.update(padded(pw));
        md.update(o, 0, Math.min(32, o.length));
        md.update(pbytes);
        md.update(id0);
        if (r >= 4 && !encMeta) md.update(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        byte[] h = md.digest();
        if (r >= 3) {
            for (int i = 0; i < 50; i++) h = md5(Arrays.copyOf(h, keyLen));
        }
        return Arrays.copyOf(h, keyLen);
    }

    /** Algorithms 4 and 5: the U value for the key, to compare with the U of the file. */
    private static boolean checkUser(byte[] key, byte[] u, byte[] id0, int r) throws Exception {
        if (u.length < 16) return false;
        if (r == 2) {
            byte[] e = rc4(key, PAD);
            return Arrays.equals(e, Arrays.copyOf(u, 32));
        }
        byte[] h = md5(PAD, id0);
        byte[] e = rc4(key, h);
        for (int i = 1; i <= 19; i++) {
            byte[] k = new byte[key.length];
            for (int j = 0; j < k.length; j++) k[j] = (byte) (key[j] ^ i);
            e = rc4(k, e);
        }
        return Arrays.equals(Arrays.copyOf(e, 16), Arrays.copyOf(u, 16));
    }

    /** Algorithm 7: the user password hidden in O, found with the owner password. */
    private static byte[] userPasswordFromOwner(byte[] ownerPw, byte[] o, int r, int keyLen) throws Exception {
        byte[] h = md5(padded(ownerPw));
        if (r >= 3) {
            for (int i = 0; i < 50; i++) h = md5(h);
        }
        byte[] key = Arrays.copyOf(h, keyLen);
        byte[] data = Arrays.copyOf(o, 32);
        if (r == 2) return rc4(key, data);
        for (int i = 19; i >= 0; i--) {
            byte[] k = new byte[key.length];
            for (int j = 0; j < k.length; j++) k[j] = (byte) (key[j] ^ i);
            data = rc4(k, data);
        }
        return data;
    }

    // ------------------------------------------------------------------ R5 and R6 (AES-256)

    private static byte[] openR5R6(int r, String password, byte[] o, byte[] u, byte[] oe, byte[] ue) throws Exception {
        if (u.length < 48 || o.length < 48 || ue.length < 32 || oe.length < 32) throw new PdfException("The security data of this PDF is damaged");
        byte[] pw;
        try {
            pw = password.getBytes("UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            pw = latin1(password);
        }
        if (pw.length > 127) pw = Arrays.copyOf(pw, 127);
        byte[] u48 = Arrays.copyOf(u, 48);
        byte[] uValSalt = Arrays.copyOfRange(u48, 32, 40);
        byte[] uKeySalt = Arrays.copyOfRange(u48, 40, 48);
        if (Arrays.equals(hash(r, pw, uValSalt, new byte[0]), Arrays.copyOf(u48, 32))) {
            byte[] ik = hash(r, pw, uKeySalt, new byte[0]);
            return aesNoPad(ik, new byte[16], Arrays.copyOf(ue, 32), false);
        }
        byte[] o48 = Arrays.copyOf(o, 48);
        byte[] oValSalt = Arrays.copyOfRange(o48, 32, 40);
        byte[] oKeySalt = Arrays.copyOfRange(o48, 40, 48);
        if (Arrays.equals(hash(r, pw, oValSalt, u48), Arrays.copyOf(o48, 32))) {
            byte[] ik = hash(r, pw, oKeySalt, u48);
            return aesNoPad(ik, new byte[16], Arrays.copyOf(oe, 32), false);
        }
        throw new PdfPasswordException("Wrong password");
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        for (byte[] p : parts) bo.write(p, 0, p.length);
        return bo.toByteArray();
    }

    /** R5: SHA-256 of password + salt (+ U). R6: the longer hash of the ISO 32000-2 standard (algorithm 2.B). */
    private static byte[] hash(int r, byte[] pw, byte[] salt, byte[] udata) throws Exception {
        byte[] k = MessageDigest.getInstance("SHA-256").digest(concat(pw, salt, udata));
        if (r == 5) return k;
        byte[] e = new byte[0];
        int round = 0;
        while (round < 64 || (e[e.length - 1] & 0xFF) > round - 32) {
            byte[] k1one = concat(pw, k, udata);
            byte[] k1 = new byte[k1one.length * 64];
            for (int i = 0; i < 64; i++) System.arraycopy(k1one, 0, k1, i * k1one.length, k1one.length);
            e = aesNoPad(Arrays.copyOfRange(k, 0, 16), Arrays.copyOfRange(k, 16, 32), k1, true);
            int mod = 0;
            for (int i = 0; i < 16; i++) mod += e[i] & 0xFF;   // 256 gives 1 when divided by 3: the sum of the bytes is enough
            mod %= 3;
            String alg = mod == 0 ? "SHA-256" : (mod == 1 ? "SHA-384" : "SHA-512");
            k = MessageDigest.getInstance(alg).digest(e);
            round++;
        }
        return Arrays.copyOf(k, 32);
    }

    private static byte[] aesNoPad(byte[] key, byte[] iv, byte[] data, boolean encrypt) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
        c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return c.doFinal(data);
    }

    // ------------------------------------------------------------------ decrypting data

    byte[] decryptString(byte[] data, int num, int gen) {
        return decrypt(data, num, gen, strMethod);
    }

    byte[] decryptStream(byte[] data, int num, int gen) {
        return decrypt(data, num, gen, stmMethod);
    }

    private byte[] decrypt(byte[] data, int num, int gen, int method) {
        try {
            if (method == NONE) return data;
            if (method == AESV3) return aesCbcPkcs(fileKey, data);
            byte[] key = objectKey(num, gen, method == AESV2);
            if (method == AESV2) return aesCbcPkcs(key, data);
            return rc4(key, data);
        } catch (Exception e) {
            return data.length > 0 ? new byte[0] : data;
        }
    }

    private byte[] objectKey(int num, int gen, boolean aes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        md.update(fileKey);
        md.update(new byte[]{(byte) num, (byte) (num >> 8), (byte) (num >> 16), (byte) gen, (byte) (gen >> 8)});
        if (aes) md.update(new byte[]{0x73, 0x41, 0x6C, 0x54});   // "sAlT"
        byte[] h = md.digest();
        return Arrays.copyOf(h, Math.min(fileKey.length + 5, 16));
    }

    /** The first 16 bytes are the start value (IV). The padding at the end is removed. */
    private static byte[] aesCbcPkcs(byte[] key, byte[] data) throws Exception {
        if (data.length < 32) return new byte[0];
        int len = (data.length - 16) / 16 * 16;
        Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(Arrays.copyOf(data, 16)));
        byte[] out = c.doFinal(data, 16, len);
        int pad = out.length > 0 ? out[out.length - 1] & 0xFF : 0;
        if (pad >= 1 && pad <= 16 && pad <= out.length) return Arrays.copyOf(out, out.length - pad);
        return out;
    }

    /** RC4, written here (the platform names for it differ). */
    static byte[] rc4(byte[] key, byte[] data) {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) s[i] = i;
        int j = 0;
        for (int i = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 0xFF)) & 0xFF;
            int t = s[i];
            s[i] = s[j];
            s[j] = t;
        }
        byte[] out = new byte[data.length];
        int a = 0, b = 0;
        for (int n = 0; n < data.length; n++) {
            a = (a + 1) & 0xFF;
            b = (b + s[a]) & 0xFF;
            int t = s[a];
            s[a] = s[b];
            s[b] = t;
            out[n] = (byte) (data[n] ^ s[(s[a] + s[b]) & 0xFF]);
        }
        return out;
    }
}
