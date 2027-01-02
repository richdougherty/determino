#!/bin/sh
# Makes Shapes.dex and Shapes.expected. R8 is the folder's r8.jar of https://android.googlesource.com/platform/prebuilts/r8
set -e
cd "$(dirname "$0")"
out=$(mktemp -d)
"$JAVA_HOME/bin/javac" --release 17 -g:source,lines -d "$out" Shapes.java
"$JAVA_HOME/bin/java" -cp "$R8" com.android.tools.r8.D8 --min-api 36 --lib "$JAVA_HOME" --output "$out" "$out"/*.class
mv "$out/classes.dex" Shapes.dex
rm -r "$out"
cargo run -q -p determino-dex --example listing -- "$PWD/Shapes.dex" > Shapes.expected
