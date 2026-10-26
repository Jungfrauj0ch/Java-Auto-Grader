#!/bin/sh
# Start the Javelit web interface.
cd "$(dirname "$0")" || exit 1

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }
exec java -jar javelit.jar run app/frontend/App.java "$@"
