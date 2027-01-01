#!/bin/sh
# Compiles some of the guests for JDK 17 too, and has a real one say what they print. JDK17 is where it is.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
java=${JDK17:-/usr/lib/jvm/java-17-openjdk-amd64}
guests="CalledByReflection Cleared Digests Formats Framed Handles Hello Kept Lambdas Loaders Locks Owners Paths Reflects Remainders States Streams Vars Zips"
rm -rf classes told shapes
for g in $guests Limits; do "$java/bin/javac" -nowarn -encoding UTF-8 -g:lines -sourcepath .. -d classes "../$g.java"; done
# It isn't there when Framed looks for it.
rm "classes/Framed\$Gone.class"
"$java/bin/javac" -g:lines -d classes StrictSums.java Naps.java Numbered.java Stops.java Suspended.java Biased.java
for g in $guests StrictSums Naps Numbered Stops Suspended; do "$java/bin/java" -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp classes "$g" < /dev/null > "$g.expected" 2>&1 || true; done
"$java/bin/java" -Xint -Xmx8m -XX:+UseSerialGC -cp classes Limits > Limits.expected 2>&1
# What a Semeru 17 prints otherwise.
if [ -n "$SEMERU17" ]; then
  for g in Naps Owners Reflects Stops Vars; do
    "$SEMERU17/bin/java" -Xdump:none -Dstdout.encoding=UTF-8 -cp classes $g > on-openj9/$g.expected 2>&1 || true
  done
fi
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
# The programs of two threads that tests/worlds/orders.rs has for 17.
"$java/bin/javac" -nowarn -g:lines -d "$work" ../Shapes.java
mkdir -p shapes
for g in "" '$Shape' '$Box' '$Kept' $(for s in FinalThenLoads MessagePassingVolatile StoreAfterMonitor StoreAfterSwap StoreBufferingPlainLoads StoreBufferingVolatile SwapFails; do echo "\$$s"; done); do cp "$work/Shapes$g.class" shapes; done
# An agent that is told of the JDK's classes.
"$java/bin/javac" -g:lines -d "$work" ../agents/Teller.java
"$java/bin/javac" -g:lines -cp "$work" -d told ../agents/OfTheJdks.java ../agents/Kept.java
printf 'Premain-Class: Teller\nCan-Retransform-Classes: true\nCan-Redefine-Classes: true\n' > "$work/agent.txt"
"$java/bin/jar" --create --date 2001-02-03T04:05:06Z --file told/agent.jar --manifest "$work/agent.txt" -C "$work" Teller.class -C "$work" 'Teller$Telling.class'
"$java/bin/java" -Xshare:off -javaagent:told/agent.jar=opts=1 -cp told OfTheJdks > OfTheJdks.expected 2>&1
