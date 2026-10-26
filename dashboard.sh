#!/bin/sh
# Compatibility alias: use the same Javelit application and options as run.sh.
exec sh "$(dirname "$0")/run.sh" "$@"
