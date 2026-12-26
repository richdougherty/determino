#!/bin/sh
# Compiles the guest that asks what modules let it do, and keeps what real JVMs say to it, with and without options. The
# inside of java.base that it uses is exported to it only while it is compiled, but for the second run.
# Usage: build.sh [HOME-OF-A-JDK-25]
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
rm -rf classes
javac -g:source,lines -d classes beside/*.java
javac -g:source,lines -d classes/mods/one $(find mods/one -name '*.java')
javac -g:source,lines -p classes/mods -d classes/mods/two --add-modules one --add-reads two=one,ALL-UNNAMED \
  --add-exports one/one.closed=two -cp classes $(find mods/two -name '*.java')
javac -g:source,lines -d classes -cp classes --add-exports java.base/jdk.internal.misc=ALL-UNNAMED \
  --add-exports java.base/sun.security.jca=ALL-UNNAMED Main.java
opened="--add-opens=java.base/java.lang=ALL-UNNAMED --add-exports=java.base/jdk.internal.misc=ALL-UNNAMED"
java -cp classes Main > expected 2>&1
java $opened -cp classes Main > opened 2>&1
if [ -n "$1" ]; then
    "$1/bin/java" -cp classes Main > expected25 2>&1
    "$1/bin/java" $opened -cp classes Main > opened25 2>&1
fi
