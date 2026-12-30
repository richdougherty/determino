#!/bin/sh
# What `CollectionNotices` prints with each collector: on a JDK 21, on one of 25, and on the Semeru JDKs that `OPENJ9` and
# `OPENJ9_25` name. The heap is such that nothing is collected that the program doesn't ask for, and that Serial and Parallel
# leave nothing behind. Left out are Shenandoah, whose pauses hang on its timing, the generational Z, and OpenJ9's gencon, where
# it hangs on the nursery's size in which part the array is.
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
says() { # JAVA NAME OPTION...
  java=$1 name=$2; shift 2
  [ ! -x "$java" ] || "$java" "$@" -cp ../classes CollectionNotices > "$name.expected" 2>&1
}
heap() { case $1 in Serial|Parallel) echo -Xmx500m;; *) echo -Xms1g -Xmx1g;; esac; }
for c in Serial Parallel G1 Z; do says "$(which java)" 21-$c $(heap $c) -XX:+Use${c}GC; done
j25=${JDK25:-/usr/lib/jvm/java-25-openjdk-amd64}/bin/java
for c in Serial Parallel G1; do says "$j25" 25-$c $(heap $c) -XX:+Use${c}GC; done
for p in optthruput optavgpause balanced; do
  says "$OPENJ9/bin/java" semeru-21-$p -Xdump:none -Xms1g -Xmx1g -Xgcpolicy:$p
  says "$OPENJ9_25/bin/java" semeru-25-$p -Xdump:none -Xms1g -Xmx1g -Xgcpolicy:$p
done
