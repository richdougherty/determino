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

# A program that is turned another way by a debugger of ours, over the JDK's own interface for that, and what both print.
port=5018
javac --release 17 -g -d files jdi/Turned.java
javac --add-modules jdk.jdi -d files jdi/Turn.java
for v in same more; do javac --release 17 -g -d "files/new/$v" "jdi/new/$v/Turned.java"; done
java -agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=$port -cp files Turned > turned.txt &
java -Dnew=files/new -cp files Turn $port > turns.txt
wait $!
# The same on a Semeru 21, without what the two don't have in common.
if [ -n "$SEMERU21" ]; then
  "$SEMERU21/bin/java" -agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=$port -cp files Turned > turned-openj9.txt &
  java -Dnew=files/new -cp files Turn $port some > turns-openj9.txt
  wait $!
fi
sed -i '/^Listening for transport/d' turned*.txt
