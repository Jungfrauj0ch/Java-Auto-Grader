#!/bin/sh
# Opens the grading engine's graphical interface.
cd "$(dirname "$0")" || exit 1

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }
exec java -cp app/backend/classes ui.gui.GraderGui app/backend/config/app.properties
