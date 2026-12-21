#!/usr/bin/env python3
"""Independent WinZip-AES zip tool, used only to check our Java code (different language, different code).
   zipaes_tool.py decrypt <zip> <password> <outdir>   - decrypts every entry, checks the authentication code
   zipaes_tool.py make <out.zip> <password> <strength 1|2|3> <ae 1|2> <name=file> ...
Uses hashlib (PBKDF2) and the 'cryptography' package (AES, used only as a block cipher)."""
import sys, os, struct, zlib, hmac, hashlib, zipfile
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes


def keystream(key, nblocks):
    enc = Cipher(algorithms.AES(key), modes.ECB()).encryptor()
    data = b"".join(struct.pack("<Q", i) + b"\0" * 8 for i in range(1, nblocks + 1))
    return enc.update(data) + enc.finalize()


def crypt(key, data):
    ks = keystream(key, (len(data) + 15) // 16)
    return bytes(a ^ b for a, b in zip(data, ks))


def derive(password, salt, keylen):
    return hashlib.pbkdf2_hmac("sha1", password.encode("utf-8"), salt, 1000, 2 * keylen + 2)


def decrypt(path, password, outdir):
    zf = zipfile.ZipFile(path)
    raw = open(path, "rb").read()
    for zi in zf.infolist():
        if zi.is_dir():
            os.makedirs(os.path.join(outdir, zi.filename), exist_ok=True)
            continue
        extra = zi.extra
        strength = ae = actual = None
        p = 0
        while p + 4 <= len(extra):
            hid, sz = struct.unpack("<HH", extra[p:p + 4])
            if hid == 0x9901:
                ae, vendor, strength, actual = struct.unpack("<H2sBH", extra[p + 4:p + 11])
            p += 4 + sz
        assert zi.compress_type == 99 and strength, "not an AES entry: " + zi.filename
        keylen = {1: 16, 2: 24, 3: 32}[strength]
        h = zi.header_offset
        n, m = struct.unpack("<HH", raw[h + 26:h + 30])
        data = raw[h + 30 + n + m: h + 30 + n + m + zi.compress_size]
        salt = data[:keylen // 2]
        ver = data[keylen // 2: keylen // 2 + 2]
        body = data[keylen // 2 + 2:-10]
        tag = data[-10:]
        dk = derive(password, salt, keylen)
        assert dk[2 * keylen:] == ver, "password check failed"
        assert hmac.new(dk[keylen:2 * keylen], body, hashlib.sha1).digest()[:10] == tag, "authentication failed"
        plain = crypt(dk[:keylen], body)
        if actual == 8:
            plain = zlib.decompress(plain, -15)
        if ae == 1:
            assert zlib.crc32(plain) & 0xffffffff == zi.CRC, "crc"
        out = os.path.join(outdir, zi.filename)
        os.makedirs(os.path.dirname(out), exist_ok=True)
        open(out, "wb").write(plain)
    print("OK")


def make(out, password, strength, ae, items):
    strength = int(strength); ae = int(ae)
    keylen = {1: 16, 2: 24, 3: 32}[strength]
    f = open(out, "wb")
    cd = b""
    n = 0
    for item in items:
        name, path = item.split("=", 1)
        plain = open(path, "rb").read()
        co = zlib.compressobj(6, zlib.DEFLATED, -15)
        comp = co.compress(plain) + co.flush()
        salt = os.urandom(keylen // 2)
        dk = derive(password, salt, keylen)
        body = crypt(dk[:keylen], comp)
        tag = hmac.new(dk[keylen:2 * keylen], body, hashlib.sha1).digest()[:10]
        data = salt + dk[2 * keylen:] + body + tag
        nb = name.encode("utf-8")
        extra = struct.pack("<HHH2sBH", 0x9901, 7, ae, b"AE", strength, 8)
        crc = zlib.crc32(plain) & 0xffffffff if ae == 1 else 0
        lho = f.tell()
        f.write(struct.pack("<IHHHHHIIIHH", 0x04034b50, 51, 0x0801, 99, 0x6000, 0x5821, crc, len(data), len(plain), len(nb), len(extra)) + nb + extra + data)
        cd += struct.pack("<IHHHHHHIIIHHHHHII", 0x02014b50, 63, 51, 0x0801, 99, 0x6000, 0x5821, crc, len(data), len(plain), len(nb), len(extra), 0, 0, 0, 0, lho) + nb + extra
        n += 1
    start = f.tell()
    f.write(cd)
    f.write(struct.pack("<IHHHHIIH", 0x06054b50, 0, 0, n, n, len(cd), start, 0))
    f.close()
    print("OK")


if __name__ == "__main__":
    if sys.argv[1] == "decrypt":
        decrypt(sys.argv[2], sys.argv[3], sys.argv[4])
    else:
        make(sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5], sys.argv[6:])
