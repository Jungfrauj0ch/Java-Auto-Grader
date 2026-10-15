#!/bin/sh
# Starts the local web dashboard. Accepts --port N, --host ADDRESS and --config FILE; "./serve.sh --help" lists all options.
cd "$(dirname "$0")" || exit 1

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }
echo "Starting the web dashboard; its address is printed below once it is ready."
exec java -cp app/backend/classes ui.cli.ServeLauncher "$@"
