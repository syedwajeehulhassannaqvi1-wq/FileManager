#!/bin/sh
# Runs the tests of our archive library on a computer with Java, GNU tar, bzip2, xz and Python 3
# (the 7z tests also need py7zr:  pip install py7zr  - an independent 7z program used to check our work;
# the zip tests need the Info-ZIP programs zip and unzip, and Python 3 with the 'cryptography' package).
# Usage: sh run_tests.sh
set -e
cd "$(dirname "$0")"
OUT=/tmp/fmarchive_build
rm -rf "$OUT" && mkdir -p "$OUT"
JAVAC="javac"
command -v javac >/dev/null 2>&1 || JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"
$JAVAC -source 8 -target 8 -Xlint:-options -d "$OUT" src/main/java/com/wajeeh/fmarchive/*.java
$JAVAC -cp "$OUT" -d "$OUT" tests/com/wajeeh/fmarchive/*.java
RUN="env LC_ALL=C.UTF-8 java -Xmx128m -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp $OUT"
$RUN com.wajeeh.fmarchive.TarTests
$RUN com.wajeeh.fmarchive.BZip2Tests
$RUN com.wajeeh.fmarchive.XzTests /tmp/fmarchive_xz_tests tests
RUN7="env LC_ALL=C.UTF-8 java -Xmx256m -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp $OUT"
$RUN7 com.wajeeh.fmarchive.SevenZTests /tmp/fmarchive_7z_tests tests
$RUN7 com.wajeeh.fmarchive.ZipTests /tmp/fmarchive_zip_tests tests
