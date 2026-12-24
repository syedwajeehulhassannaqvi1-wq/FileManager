#!/usr/bin/env python3
"""Extracts a 7z archive with py7zr (independent implementation), for the tests.  Usage: extract_7z.py ARCHIVE OUTDIR"""
import sys, py7zr
with py7zr.SevenZipFile(sys.argv[1]) as z:
    z.extractall(sys.argv[2])
with py7zr.SevenZipFile(sys.argv[1]) as z:
    if z.testzip() is not None:
        sys.exit("py7zr found a damaged file")
