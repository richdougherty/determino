#!/bin/sh
# The program that is debugged, and what the JDK's own jdb says of it on a real JVM. Needs a JDK 21.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
javac -g -d files ./*.java shop/*.java
port=5017
java -agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=$port -cp files Debugged > /dev/null &
sleep 2
# Each command once the last has been answered.
(while read -r line; do sleep 0.7; echo "$line"; done < commands.txt; sleep 1) | jdb -attach $port > real.txt 2>&1 || true
