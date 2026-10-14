#!/bin/sh
# Starts the local Javelit dashboard for the latest grading run.
cd "$(dirname "$0")" || exit 1
if [ -f javelit.jar ]; then
    exec java -jar javelit.jar run app/dashboard/ResultsDashboard.java
elif [ -f .tools/javelit.jar ]; then
    exec java -jar .tools/javelit.jar run app/dashboard/ResultsDashboard.java
elif command -v javelit >/dev/null 2>&1; then
    exec javelit run app/dashboard/ResultsDashboard.java
else
    echo "Javelit is missing. Install JBang, then run: jbang app install javelit@javelit" >&2
    echo "Or download the standalone jar to .tools/javelit.jar from:" >&2
    echo "https://repo1.maven.org/maven2/io/javelit/javelit/0.86.0/javelit-0.86.0-all.jar" >&2
    exit 1
fi
