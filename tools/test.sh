#!/bin/sh
# Runs every automated test: each backend suite in app/backend/test, then the frontend checks.
# Developer tool only; using the program needs just compile.sh and run.sh.
cd "$(dirname "$0")/.." || exit 1

OUT=output/test-classes
rm -rf "$OUT" && mkdir -p "$OUT"
find app/backend/src app/backend/test -name "*.java" | sed 's/.*/"&"/' > test-sources.txt
javac --release 17 -encoding UTF-8 -d "$OUT" @test-sources.txt || { rm -f test-sources.txt; echo "Test compilation failed."; exit 1; }
rm -f test-sources.txt

# Every *Test class is an entry point; each runs in its own JVM and the first failure stops the run.
for file in $(cd app/backend/test && find . -name "*Test.java" | sort); do
    test=$(echo "$file" | sed 's|^\./||; s|\.java$||; s|/|.|g')
    java -cp "$OUT" "$test" || exit "$?"
done

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }
FRONTEND_OUT=output/frontend-test-classes
FRONTEND_CP=lib/javelit.jar:app/backend/classes
mkdir -p "$FRONTEND_OUT"
javac -encoding UTF-8 -cp "$FRONTEND_CP" -d "$FRONTEND_OUT" app/frontend/App.java app/frontend/test/*.java || exit 1
for file in app/frontend/test/*Test.java; do
    java -cp "$FRONTEND_CP:$FRONTEND_OUT" "$(basename "$file" .java)" || exit "$?"
done
echo "All tests passed."
