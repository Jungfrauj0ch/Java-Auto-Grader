#!/bin/sh
# Compiles the backend into app/backend/classes; run.sh calls this before starting the app.
# In the submission ZIP (src/frontend/App.java present) it compiles src into classes instead.
cd "$(dirname "$0")" || exit 1

SRC_DIR="app/backend/src"
CLASSES_DIR="app/backend/classes"
SOURCES_FILE="sources.txt"
JAVA_RELEASE=17
if [ -f src/frontend/App.java ]; then
    SRC_DIR=src
    CLASSES_DIR=classes
    JAVA_RELEASE=21
fi

# Start from an empty folder so classes of deleted or renamed sources never linger.
rm -rf "$CLASSES_DIR"
mkdir -p "$CLASSES_DIR"

# Quote each path so folders with spaces still work.
find "$SRC_DIR" -name "*.java" | sed 's/.*/"&"/' > "$SOURCES_FILE"

javac --release "$JAVA_RELEASE" -encoding UTF-8 -cp lib/javelit.jar -d "$CLASSES_DIR" @"$SOURCES_FILE"
status=$?

rm -f "$SOURCES_FILE"
if [ "$status" -eq 0 ]; then
    echo "Compilation successful."
else
    echo "Compilation failed."
fi
exit "$status"
