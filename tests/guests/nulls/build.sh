#!/bin/sh
# Compiles `Nulls` with the names of the locals and without, and has real JVMs say what they print.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
j25=${JDK25:-/usr/lib/jvm/java-25-openjdk-amd64}
for with in names plain; do
  [ $with = names ] && debug=-g || debug=-g:lines
  javac $debug -d classes/$with Nulls.java
  java -Xint -cp classes/$with Nulls > $with.expected 2>&1 || true
  [ ! -x "$j25/bin/java" ] || "$j25/bin/java" -Xint -cp classes/$with Nulls > $with.expected25 2>&1 || true
  [ -z "$JDK28" ] || "$JDK28/bin/java" -Xint -cp classes/$with Nulls > $with.expected28 2>&1 || true
  [ -z "$SEMERU21" ] || "$SEMERU21/bin/java" -Xdump:none -cp classes/$with Nulls > $with.expectedj9 2>&1 || true
done
