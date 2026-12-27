#!/usr/bin/env python3
"""Makes 7z archives with py7zr (an independent implementation) in many methods, for the tests.
Usage: make_7z_fixtures.py SRCDIR OUTDIR     (needs: pip install py7zr)"""
import sys, os, lzma
import py7zr
from py7zr import FILTER_BZIP2, FILTER_DEFLATE, FILTER_COPY, FILTER_CRYPTO_AES256_SHA256

src, out = sys.argv[1:3]
os.makedirs(out, exist_ok=True)
L2 = {"id": lzma.FILTER_LZMA2, "preset": 6}
cases = {
    "lzma2": [L2],
    "lzma1": [{"id": lzma.FILTER_LZMA1, "preset": 6}],
    "lzma2_p0": [{"id": lzma.FILTER_LZMA2, "preset": 0}],
    "lzma2_p9": [{"id": lzma.FILTER_LZMA2, "preset": 9}],
    "lzma1_lc0lp2pb0": [{"id": lzma.FILTER_LZMA1, "preset": 4, "lc": 0, "lp": 2, "pb": 0}],
    "lzma2_lc4": [{"id": lzma.FILTER_LZMA2, "preset": 4, "lc": 4, "lp": 0, "pb": 1}],
    "x86": [{"id": lzma.FILTER_X86}, L2],
    "arm": [{"id": lzma.FILTER_ARM}, L2],
    "armt": [{"id": lzma.FILTER_ARMTHUMB}, L2],
    "ppc": [{"id": lzma.FILTER_POWERPC}, L2],
    "sparc": [{"id": lzma.FILTER_SPARC}, L2],
    "delta": [{"id": lzma.FILTER_DELTA, "dist": 4}, L2],
    "bzip2": [{"id": FILTER_BZIP2}],
    "deflate": [{"id": FILTER_DEFLATE}],
    "copy": [{"id": FILTER_COPY}],
}
for name, f in cases.items():
    with py7zr.SevenZipFile(os.path.join(out, "p_%s.7z" % name), "w", filters=f) as z:
        z.writeall(src, "tree")
aes = [{"id": lzma.FILTER_LZMA2, "preset": 5}, {"id": FILTER_CRYPTO_AES256_SHA256}]
with py7zr.SevenZipFile(os.path.join(out, "p_aes.7z"), "w", password="s\u00e9cret \u067e\u0627\u0633", filters=aes) as z:
    z.writeall(src, "tree")
with py7zr.SevenZipFile(os.path.join(out, "p_aes_hdr.7z"), "w", password="abc", header_encryption=True, filters=aes) as z:
    z.writeall(src, "tree")
