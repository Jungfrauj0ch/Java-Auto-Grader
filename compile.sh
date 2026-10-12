#!/bin/sh
# Compiles app/backend/src into app/backend/classes (macOS / Linux counterpart of compile.bat).
cd "$(dirname "$0")" || exit 1

mkdir -p app/backend/classes
find app/backend/src -name "*.java" > sources.txt
javac --release 17 -encoding UTF-8 -d app/backend/classes @sources.txt
status=$?
rm -f sources.txt

if [ "$status" -eq 0 ]; then echo "Compilation successful."; else echo "Compilation failed."; fi
exit $status
