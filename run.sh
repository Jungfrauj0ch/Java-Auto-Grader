#!/bin/sh
# Compiles, then runs the auto grader.
# Usage: ./run.sh                                      (uses app/backend/config/app.properties)
#        ./run.sh app/backend/config/dummy.properties  (any other config file)
cd "$(dirname "$0")" || exit 1

CLASSES_DIR="app/backend/classes"
CONFIG_FILE="${1:-app/backend/config/app.properties}"

./compile.sh || exit $?

java -cp "$CLASSES_DIR" Main "$CONFIG_FILE"
