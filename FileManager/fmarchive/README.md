# fmarchive

Our own archive library for File Manager. Written for this project, no third-party code.

## What it does now
- `TarInputStream` reads tar archives: old Unix tar, POSIX ustar, GNU tar (long names, big numbers) and PAX
  (long names, any letters, sizes over 8 GB, exact times). Symbolic links, hard links, folders, special entries and
  GNU sparse files are recognised. Damaged or cut files give a clean `IOException`, never a crash or an endless loop.
- `TarOutputStream` writes tar archives (POSIX ustar, with PAX headers for long names, non-English letters,
  files over 8 GB and times with milliseconds). Folders and files.
- `.tar.gz` = these two classes wrapped in `java.util.zip.GZIPInputStream` / `GZIPOutputStream` (part of Java itself).

- `BZip2InputStream` unpacks bzip2 data (`.bz2` and `.tar.bz2`): all block sizes, several streams one after another
  (pbzip2), checks every block CRC and the whole-stream CRC, ignores data after the last stream like the bzip2 program.
  Damaged or cut data gives a clean `IOException`. (Only unpacking: the app never needs to make bzip2 files.)

- `XZInputStream` unpacks `.xz` and `.tar.xz`: LZMA2 with the Delta, x86, ARM, ARM Thumb, PowerPC and SPARC filters,
  several blocks and several streams one after another, stream padding, and every check (CRC32, CRC64, SHA-256)
  plus the block index is verified. `LzmaDecoder`, `LzmaInputStream`, `Lzma2InputStream`, `BcjInputStream`,
  `DeltaInputStream` and `Crc64` are the parts it is built from.
- `SevenZReader` opens 7z archives: Copy, LZMA, LZMA2, Deflate, BZip2, Delta, x86 / ARM / ARM Thumb / PowerPC /
  SPARC converters and AES-256 (password, also when the file names are encrypted). Checks every file CRC. A missing
  or wrong password gives `SevenZPasswordException`; damaged files give a clean `IOException`.
- `SevenZWriter` creates 7z archives (LZMA in one solid block, like 7-Zip's default; folders, empty files, times,
  Urdu and other non-English names). `LzmaEncoder` is the packer inside it (range coder, hash-chain match finder).
  (BCJ2, PPMd and zstd inside 7z are not supported; the reader says so with a clear message.)

- `ZipReader` opens zip files, also password protected ones: WinZip AES (128 / 192 / 256 bit, AE-1 and AE-2) and the
  old "ZipCrypto" password, stored and deflated entries, zip64, Urdu / Hindi / any names (UTF-8 or Latin-1), data
  descriptors, zips with data in front. Checks every CRC and AES authentication code. A missing or wrong password
  gives `ZipPasswordException`; damaged files give a clean `IOException`.
- `ZipAesWriter` creates zip files with a password (AES-256, AE-2, deflated), folders, Urdu and other names, many
  files (zip64 table of contents). `ZipAesCtr` is the AES counter mode + PBKDF2 inside both.
  (One file inside a password zip must be smaller than 4 GB.)

All of this was written from the public format descriptions (xz, LZMA, 7z, zip, WinZip AES), with no code copied from any other
library, so it has no third-party licence to show.

## Rules for this library
- Java 8 only, no lambdas, no Android classes: it works on every Android version of the app (minSdk 24) and can be
  tested on any computer.
- Streams only: a 300 MB file needs no more memory than a 1 KB file.

## Tests
`sh run_tests.sh` (needs Java, GNU tar, bzip2, xz and Python 3 with `pip install py7zr`). 82 checks for tar,
315 for bzip2, 117 for xz and 100 for 7z and 228 for zip. The 7z and xz tests are checked against independent programs
(the real `xz`, Python's `lzma` = liblzma, and `py7zr`) in both directions; the zip tests use Info-ZIP and a separate Python AES program (`tests/zipaes_tool.py`).

Xz (117 checks): every kind of data x all four checks x presets 0-9 made by Python's lzma; all branch/delta
filters; the real `xz` program with blocks, threads and joined streams; odd read sizes; `.tar.xz`; every byte of a
small file changed three ways and every cut length (only clean errors, never wrong data); 300 MB of zeros with
a small memory limit.

7z (100 checks): 17 archives made by py7zr (LZMA, LZMA2 at several settings, BCJ filters, Delta, BZip2, Deflate,
Copy, AES, encrypted names) open with our reader with identical files; our archives open with py7zr and with
our reader; the encoder on 41 tiny sizes, longest matches, matches 3.9 MB back and 14 MB of data with a sliding
window; missing and wrong passwords; about 10,000 damaged archives (with the header CRCs repaired so the parser
is really tested) give only clean errors.

Tar (82 checks):
- our archives are opened by GNU tar and by Python's tarfile and give identical files and folders (compared with `diff -r`),
- archives made by GNU tar (gnu, pax, posix, ustar, v7; with and without gzip) and by Python (GNU, PAX, USTAR) are read
  by us with identical results (symbolic links, hard links, Urdu / Japanese / emoji names, names over 255 letters),
- 4000 damaged archives and 40 cut archives give only clean errors,
- a 9 GB file inside an archive, and 300 MB streamed with a 128 MB memory limit,
- octal and base-256 numbers, times in the years 1960 and 2300.

Bzip2 (315 checks):
- 22 kinds of data (empty, 1 byte, text, 10 MB of zeros, random data, runs of 1 to 1,000,000 equal bytes around the
  4-byte-run and 255/256-count edges, all byte values, alternating bytes, 20 MB mixed) at levels 1 to 9, made by the real
  `bzip2`: every result is identical to the original,
- made by Python's `bz2` (one-shot and incremental), and three streams joined together,
- garbage or zero padding after the last stream is ignored,
- read sizes from 1 byte to 64 KB and sources that deliver 1 byte at a time,
- a `.tar.bz2` made by GNU tar is unpacked by `BZip2InputStream` + `TarInputStream` together,
- 40 cut files, 5000 files with changed bits and 3000 with damaged tables: only clean errors,
- speed about 16 MB/s on the test computer, and 200 MB of zeros (a 600 byte "bomb") streamed in a 128 MB memory limit.

## Where it is used
`ArchiveUtil` in the app: creating and extracting `.tar`, `.tar.gz`/`.tgz`, `.7z` (with password), `.gz` single files (GZIP part), and opening `.bz2`, `.tar.bz2`, `.xz` and `.tar.xz`.
