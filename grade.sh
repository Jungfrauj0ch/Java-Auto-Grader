#!/bin/sh
# Grading engine command line. Run "./grade.sh help" for usage; no arguments opens the menu.
cd "$(dirname "$0")" || exit 1

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }
exec java -cp app/backend/classes ui.cli.GraderCli "$@"
