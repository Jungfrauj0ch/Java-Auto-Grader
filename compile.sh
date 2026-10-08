#!/bin/sh
cd "$(dirname "$0")"
mkdir -p classes
find src -name "*.java" > sources.txt
javac --release 17 -encoding UTF-8 -d classes -cp "lib/*" @sources.txt
status=$?
rm -f sources.txt
exit $status
