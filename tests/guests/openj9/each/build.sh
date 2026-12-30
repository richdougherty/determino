#!/bin/sh
# Compiles these for JDK 17 and later, and has a real Semeru of each version print what is expected.
# SEMERU17, SEMERU21 and SEMERU25 say where they are.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
javac --release 17 -nowarn -g:lines -d classes ./*.java ../Places.java
for v in 17 21 25; do
  eval "jdk=\$SEMERU$v"
  [ -n "$jdk" ] || continue
  for g in Lookups Permission Causes Refuses; do
    "$jdk/bin/java" -Xdump:none -cp classes $g > $g-$v.expected 2>&1
  done
done
[ -z "$SEMERU17" ] || "$SEMERU17/bin/java" -Xdump:none -cp classes Places > ../Places-17.expected
