#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"
if [ ! -f javelit.jar ]; then
    echo "javelit.jar is required. See README.md for installation." >&2
    exit 1
fi
mkdir -p output/frontend-test-classes
javac -encoding UTF-8 -cp javelit.jar -d output/frontend-test-classes app/frontend/App.java app/frontend/test/FrontendStateTest.java
java -cp "javelit.jar:output/frontend-test-classes" FrontendStateTest
