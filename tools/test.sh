#!/bin/sh
# Runs the automated tests in app/backend/test. Developer tool only; using the app needs just
# compile.sh and run.sh.
#   tools/test.sh          unit tests, then end-to-end tests
#   tools/test.sh unit     unit tests only (fast)
#   tools/test.sh e2e      end-to-end tests only (grades real submissions, about a minute)
cd "$(dirname "$0")/.." || exit 1

MODE=${1:-all}
OUT=output/test-classes
rm -rf "$OUT" && mkdir -p "$OUT"
find app/backend/src app/backend/test -name "*.java" | sed 's/.*/"&"/' > test-sources.txt
javac --release 17 -encoding UTF-8 -d "$OUT" @test-sources.txt || { rm -f test-sources.txt; echo "Test compilation failed."; exit 1; }
rm -f test-sources.txt

failed=0
run_suites() {
    for file in $(cd app/backend/test && find . -name "*Test.java" | sort); do
        case "$file" in
            ./e2e/*) [ "$1" = e2e ] || continue ;;
            *) [ "$1" = unit ] || continue ;;
        esac
        test=$(echo "$file" | sed 's|^\./||; s|\.java$||; s|/|.|g')
        java -cp "$OUT" "$test" || failed=1
    done
}

[ "$MODE" = e2e ] || { echo "== Unit tests"; run_suites unit; }
[ "$MODE" = unit ] || { echo "== End-to-end tests"; run_suites e2e; }

if [ "$failed" -ne 0 ]; then
    echo "Some tests failed."
    exit 1
fi
echo "All tests passed."
