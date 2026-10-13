#!/bin/sh
# AI-assisted with Codex: batch launcher, also accepting a legacy config path or CLI commands/options.
cd "$(dirname "$0")" || exit 1

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }
exec java -cp app/backend/classes Main "$@"
