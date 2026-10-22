#!/bin/sh
cd "$(dirname "$0")"
rm -rf out/test && mkdir -p out/test
find src test -name "*.java" > sources.txt
javac --release 17 -encoding UTF-8 -d out/test @sources.txt || { rm -f sources.txt; exit 1; }
rm -f sources.txt
java -cp out/test grader.ArrangementSelfTest "$@"
