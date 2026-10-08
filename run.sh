#!/bin/sh
cd "$(dirname "$0")"
SEP=":"
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=";" ;; esac
java -cp "classes${SEP}lib/*" grader.App "$@"
