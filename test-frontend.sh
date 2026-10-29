#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"
if [ ! -f javelit.jar ]; then
    echo "javelit.jar is required. See README.md for installation." >&2
    exit 1
fi
sh compile.sh
mkdir -p output/frontend-test-classes
javac -encoding UTF-8 -cp "javelit.jar:app/backend/classes" -d output/frontend-test-classes app/frontend/App.java app/frontend/test/FrontendStateTest.java app/frontend/test/FrontendScoresheetTest.java app/frontend/test/PerformanceDashboardTest.java
java -cp "javelit.jar:app/backend/classes:output/frontend-test-classes" FrontendStateTest
java -cp "javelit.jar:app/backend/classes:output/frontend-test-classes" FrontendScoresheetTest
java -cp "javelit.jar:app/backend/classes:output/frontend-test-classes" PerformanceDashboardTest
