#!/bin/sh
# Compiles the active sources. The release ZIP uses src/classes/lib.
# Usage: ./compile.sh
cd "$(dirname "$0")" || exit 1

SRC_DIR="app/backend/src"
CLASSES_DIR="app/backend/classes"
SOURCES_FILE="sources.txt"
JAVA_RELEASE=17
LIBRARY_CP=.
if [ -f src/frontend/App.java ]; then
    SRC_DIR=src
    CLASSES_DIR=classes
    JAVA_RELEASE=21
    LIBRARY_CP=lib/javelit.jar
fi

mkdir -p "$CLASSES_DIR"

# Quote each path so folders with spaces still work.
find "$SRC_DIR" -name "*.java" | sed 's/.*/"&"/' > "$SOURCES_FILE"

javac --release "$JAVA_RELEASE" -encoding UTF-8 -cp "$LIBRARY_CP" -d "$CLASSES_DIR" @"$SOURCES_FILE"
status=$?

rm -f "$SOURCES_FILE"
if [ "$status" -eq 0 ]; then
    echo "Compilation successful."
else
    echo "Compilation failed."
fi
exit "$status"
