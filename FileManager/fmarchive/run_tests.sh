#!/bin/sh
set -e
cd "$(dirname "$0")"
OUT=/tmp/fmarchive_build
rm -rf "$OUT" && mkdir -p "$OUT"
JAVAC="javac"
command -v javac >/dev/null 2>&1 || JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"
$JAVAC -source 8 -target 8 -Xlint:-options -d "$OUT" src/main/java/com/wajeeh/fmarchive/*.java
$JAVAC -cp "$OUT" -d "$OUT" tests/com/wajeeh/fmarchive/*.java
RUN="env LC_ALL=C.UTF-8 java -Xmx128m -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp $OUT"
RUNZ="env LC_ALL=C.UTF-8 java -Xmx256m -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp $OUT"
$RUNZ com.wajeeh.fmarchive.ZipTests /tmp/fmarchive_zip_tests tests
