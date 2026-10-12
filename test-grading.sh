#!/bin/sh
# Compiles the sources plus app/backend/test and runs the grading engine self-test.
cd "$(dirname "$0")" || exit 1

OUT=output/test-classes
rm -rf "$OUT" && mkdir -p "$OUT"
find app/backend/src app/backend/test -name "*.java" > test-sources.txt
javac --release 17 -encoding UTF-8 -d "$OUT" @test-sources.txt || { rm -f test-sources.txt; echo "Test compilation failed."; exit 1; }
rm -f test-sources.txt
exec java -cp "$OUT" grading.GradingSelfTest
