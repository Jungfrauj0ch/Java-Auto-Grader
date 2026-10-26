#!/bin/sh
# Grading engine command line. Run "./grade.sh help" for usage; no arguments opens the menu.
cd "$(dirname "$0")" || exit 1

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }
app_classes=app/backend/classes
if [ -f src/frontend/App.java ]; then app_classes=classes; fi
exec java -cp "$app_classes" ui.cli.GraderCli "$@"
