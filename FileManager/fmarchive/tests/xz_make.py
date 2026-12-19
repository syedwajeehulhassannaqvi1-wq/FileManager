#!/usr/bin/env python3
"""Makes an .xz file with Python's lzma module (liblzma), for the tests.
Usage: xz_make.py IN OUT CHECK PRESET [FILTER[:ARG] ...]
CHECK = none | crc32 | crc64 | sha256. FILTER = x86 arm armthumb powerpc sparc delta:DIST (before LZMA2)."""
import sys, lzma

src, dst, check, preset = sys.argv[1:5]
checks = {"none": lzma.CHECK_NONE, "crc32": lzma.CHECK_CRC32, "crc64": lzma.CHECK_CRC64, "sha256": lzma.CHECK_SHA256}
names = {"x86": lzma.FILTER_X86, "arm": lzma.FILTER_ARM, "armthumb": lzma.FILTER_ARMTHUMB,
         "powerpc": lzma.FILTER_POWERPC, "sparc": lzma.FILTER_SPARC, "delta": lzma.FILTER_DELTA}
filters = []
for f in sys.argv[5:]:
    name, _, arg = f.partition(":")
    d = {"id": names[name]}
    if name == "delta":
        d["dist"] = int(arg or "1")
    filters.append(d)
filters.append({"id": lzma.FILTER_LZMA2, "preset": int(preset)})
data = open(src, "rb").read()
open(dst, "wb").write(lzma.compress(data, format=lzma.FORMAT_XZ, check=checks[check], filters=filters))
