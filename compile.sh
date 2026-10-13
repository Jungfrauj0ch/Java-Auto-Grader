#!/bin/sh
# Compiles every Java source file under app/backend/src into app/backend/classes.
# Usage: ./compile.sh
cd "$(dirname "$0")" || exit 1

SRC_DIR="app/backend/src"
CLASSES_DIR="app/backend/classes"
SOURCES_FILE="sources.txt"

mkdir -p "$CLASSES_DIR"

# Quote each path so folders with spaces still work.
find "$SRC_DIR" -name "*.java" | sed 's/.*/"&"/' > "$SOURCES_FILE"

javac --release 17 -encoding UTF-8 -d "$CLASSES_DIR" @"$SOURCES_FILE"
status=$?

rm -f "$SOURCES_FILE"
if [ "$status" -eq 0 ]; then
    echo "Compilation successful."
else
    echo "Compilation failed."
fi
exit "$status"
