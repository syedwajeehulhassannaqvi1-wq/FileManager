#!/bin/sh
# Runs the tests of our player library on a computer with Java.
# Usage: sh run_tests.sh
set -e
cd "$(dirname "$0")"
OUT=/tmp/fmplayer_build
rm -rf "$OUT" && mkdir -p "$OUT"
JAVAC="javac"
command -v javac >/dev/null 2>&1 || JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"
$JAVAC -source 8 -target 8 -Xlint:-options -encoding UTF-8 -d "$OUT" src/main/java/com/wajeeh/fmplayer/*.java
$JAVAC -cp "$OUT" -encoding UTF-8 -d "$OUT" tests/com/wajeeh/fmplayer/*.java
RUN="env LC_ALL=C.UTF-8 java -Xmx256m -Dfile.encoding=UTF-8 -cp $OUT"
$RUN com.wajeeh.fmplayer.SubtitleTests
$RUN com.wajeeh.fmplayer.DspTests
$RUN com.wajeeh.fmplayer.EditTests
$RUN com.wajeeh.fmplayer.GeometryTests
