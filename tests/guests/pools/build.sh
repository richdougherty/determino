#!/bin/sh
# What `Pools` prints with each collector: on a JDK 21, on one of 25, and on the Semeru JDKs that `OPENJ9` and `OPENJ9_25` name.
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
says() { # JAVA NAME OPTION...
  java=$1 name=$2; shift 2
  [ ! -x "$java" ] || "$java" -Xmx2g "$@" -cp ../classes Pools > "$name.expected" 2>&1
}
more=-XX:+UnlockExperimentalVMOptions
for c in Serial Parallel G1 Shenandoah Z Epsilon; do says "$(which java)" 21-$c $more -XX:+Use${c}GC; done
says "$(which java)" 21-ZGenerational -XX:+UseZGC -XX:+ZGenerational
j25=${JDK25:-/usr/lib/jvm/java-25-openjdk-amd64}/bin/java
for c in Serial Parallel G1 Shenandoah Z Epsilon; do says "$j25" 25-$c $more -XX:+Use${c}GC; done
for p in gencon optthruput optavgpause balanced metronome nogc; do
  says "$OPENJ9/bin/java" semeru-21-$p -Xdump:none -Xgcpolicy:$p
  says "$OPENJ9_25/bin/java" semeru-25-$p -Xdump:none -Xgcpolicy:$p
done
# How often the nursery was collected by itself hangs on how much was made before; here it never is.
sed -i 's/scavenge=[0-9]*/scavenge=0/' semeru-*-gencon.expected
