#!/bin/sh
# Runs the tests of our PDF library (needs only Java). The test files are in tests/data (made by tests/make_fixtures.py).
# Usage: sh run_tests.sh
set -e
cd "$(dirname "$0")"
OUT=/tmp/fmpdf_test_build
rm -rf "$OUT" && mkdir -p "$OUT"
JAVAC="javac"
command -v javac >/dev/null 2>&1 || JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"
$JAVAC -source 8 -target 8 -Xlint:-options -encoding UTF-8 -d "$OUT" src/main/java/com/wajeeh/fmpdf/*.java
$JAVAC -cp "$OUT" -encoding UTF-8 -d "$OUT" tests/com/wajeeh/fmpdf/*.java
env LC_ALL=C.UTF-8 java -Xmx512m -Dfile.encoding=UTF-8 -cp "$OUT" com.wajeeh.fmpdf.PdfTests
env LC_ALL=C.UTF-8 java -Dfile.encoding=UTF-8 -cp "$OUT" com.wajeeh.fmpdf.OcrLogTests
