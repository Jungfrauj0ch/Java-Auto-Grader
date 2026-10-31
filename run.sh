#!/bin/sh
# Compiles the backend, then opens the Javelit app in the browser (http://localhost:8080).
cd "$(dirname "$0")" || exit 1

java_major=$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1)
javac_major=$(javac -version 2>&1 | sed -n 's/^javac \([0-9]*\).*/\1/p' | head -n 1)
if [ -z "$java_major" ] || [ -z "$javac_major" ] || [ "$java_major" -lt 21 ] || [ "$javac_major" -lt 21 ]; then
    echo "Javelit requires JDK 21 or newer. Put that JDK's java and javac on PATH, then run again." >&2
    exit 1
fi

app_source=app/frontend/App.java
app_classes=app/backend/classes
javelit_jar=lib/javelit.jar
if [ -f src/frontend/App.java ]; then
    app_source=src/frontend/App.java
    app_classes=classes
fi
if [ ! -f "$javelit_jar" ]; then
    echo "Javelit is missing: $javelit_jar. Restore the bundled library before launching." >&2
    exit 1
fi

# Page-wide CSS (wider column, tighter spacing) kept next to App.java.
head_file="$(dirname "$app_source")/compact-head.html"
headers_option=""
[ -f "$head_file" ] && headers_option="--headers-file=$head_file"

sh compile.sh >/dev/null || { echo "Compilation failed. Run ./compile.sh to see the errors."; exit 1; }

# Javelit fails with "wrong name: App" unless it starts from the folder's exact spelling on disk
# (a symlinked or differently cased path, for example), so switch to that spelling first.
real_dir=$(java -cp "$app_classes" ui.javelit.RealPath 2>/dev/null) && cd "$real_dir" || exit 1
exec java "-Dautograder.classes=$app_classes" -jar "$javelit_jar" run "-cp=$app_classes" \
    ${headers_option:+"$headers_option"} "$app_source" "$@"
