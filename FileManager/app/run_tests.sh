#!/bin/sh
# Runs the tests of Copy / Move / Share-type logic on a computer with Java (no Android needed).
# Usage: sh run_tests.sh
set -e
cd "$(dirname "$0")"
OUT=/tmp/fmapp_build
rm -rf "$OUT" && mkdir -p "$OUT"
JAVAC="javac"
command -v javac >/dev/null 2>&1 || JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"
SRC=src/main/java/com/wajeeh/filemanager
$JAVAC -source 8 -target 8 -Xlint:-options -encoding UTF-8 -d "$OUT" $SRC/Progress.java $SRC/Arrivals.java $SRC/FileMover.java $SRC/ShareMime.java $SRC/TrashCore.java $SRC/SplitPlan.java $SRC/StepTime.java $SRC/WavParts.java $SRC/Mp4Length.java $SRC/TrimTimeline.java ../app/src/main/java/com/wajeeh/fmedit/PcmCutter.java
$JAVAC -cp "$OUT" -encoding UTF-8 -d "$OUT" tests/com/wajeeh/filemanager/*.java
env LC_ALL=C.UTF-8 java -Xmx256m -Dfile.encoding=UTF-8 -cp "$OUT" com.wajeeh.filemanager.MoveTests
env LC_ALL=C.UTF-8 java -Xmx256m -Dfile.encoding=UTF-8 -cp "$OUT" com.wajeeh.filemanager.TrashTests
env LC_ALL=C.UTF-8 java -cp "$OUT" com.wajeeh.filemanager.SplitTests
for t in StepTimeTests TrimTimelineTests; do java -cp "$OUT" com.wajeeh.filemanager.$t; done
