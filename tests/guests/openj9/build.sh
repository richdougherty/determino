#!/bin/sh
# What OpenJ9 does of its own, and what programs from the folder above print there. Needs `OPENJ9`, a Semeru JDK 21; without
# it only the classes are made.
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
javac -nowarn -g:lines -d classes ./*.java
[ -n "$OPENJ9" ] || exit 0
for g in Tells OneThread Removes Uses Stays Again; do
  "$OPENJ9/bin/java" -Xdump:none -cp classes $g > $g.expected
done
# Its methods are compiled when they are called for the second time.
"$OPENJ9/bin/java" -Xdump:none '-Xjit:count=1,disableAsyncCompilation,limit={Bounds.*}' -cp classes Bounds > Bounds.expected
# With OPENJ9_25, one of 25.
[ -z "$OPENJ9_25" ] || "$OPENJ9_25/bin/java" -Xdump:none -cp classes Newest > Newest.expected
for v in 21 25; do
  jdk=$OPENJ9
  [ $v = 21 ] || jdk=$OPENJ9_25
  [ -z "$jdk" ] || "$jdk/bin/java" -Xdump:none -cp classes Places > Places-$v.expected
done
# What depends on its class library too is in semeru/.
for g in $(cd semeru && ls | sed 's/\.expected//'); do
  "$OPENJ9/bin/java" -Xdump:none -Dstdout.encoding=UTF-8 -cp ../classes $g > semeru/$g.expected 2>&1
done
for g in $(cat others.txt); do
  "$OPENJ9/bin/java" -Xdump:none -Dstdout.encoding=UTF-8 -cp ../classes $g > others/$g.expected 2>&1
done
