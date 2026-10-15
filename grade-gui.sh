#!/bin/sh
# Opens the grading engine's graphical interface.
cd "$(dirname "$0")" || exit 1

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }
# AI-assisted with Codex: forward a legacy config path or named options without losing overrides.
exec java -cp app/backend/classes ui.cli.GuiLauncher "$@"
