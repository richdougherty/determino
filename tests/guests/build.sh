#!/bin/sh
# Compiles the guests' Java, and has a real JVM say what the guests that are held against it print. Needs a JDK 21.
set -e
cd "$(dirname "$0")"
# A JVM that is given options so says it among its output.
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
# One guest asks the JDK's own Unsafe, another its continuations, and one has the Vector API.
inside="--add-exports java.base/jdk.internal.misc=ALL-UNNAMED --add-exports java.base/jdk.internal.vm.annotation=ALL-UNNAMED --add-exports java.base/jdk.internal.vm=ALL-UNNAMED --add-modules jdk.incubator.vector"
javac $inside --add-exports java.base/sun.net.dns=ALL-UNNAMED -g:lines -d classes ./*.java near/*.java far/*.java
# Two classes that the guest misses.
rm 'classes/MissingTypes$Plugin.class' 'classes/MissingTypes$Gone.class'
javac --enable-preview --release 21 -g:lines -d classes preview/*.java
# Two have a call site of their own where the compiler puts one for a lambda.
LC_ALL=C sed -i 's,java/lang/invoke/LambdaMetafactory,Calling$SitesByReplacedMetafactory,' 'classes/Calling$WaitsByDynamicSite.class' 'classes/Calling$WaitsForDynamicTarget.class'
mkdir -p classes/META-INF/services
echo 'Loads$Runs' > classes/META-INF/services/java.lang.Runnable
echo 'A file beside the classes.' > classes/loads.txt
# With what the compiler writes of parameters if it is told to.
javac -nowarn -parameters -g:lines -d classes Told.java
# With its locals' names.
javac -g -d classes Evaluates.java watched/*.java
java -Dstdout.encoding=UTF-8 -cp classes watched.Meanings > watched/Meanings.expected
# At a pseudoterminal.
python3 terminals.py > Terminals.expected
for g in Arithmetic Library Wider Timed Streams Paths States Places Owners Bytes Layout Reflects Formats Elements Loads Handles Proxies Vars Dyn Notes Kept Fails Loaders Apart Carried Walks Resumes Zips Logs Cut Told Pairs Devices Wants Appends Digests Compared Agrees AgreesNoMore Unlinked Modes Copying InheritedFields WideTexts CharsAt MovesWithin LooksAhead Uncut KindOfService CapturesHidden CalledByReflection InterfaceCalls; do java $inside -Dstdout.encoding=UTF-8 -cp classes $g > $g.expected 2>&1; done
# Wants was run on a machine without IPv6, as the model's are.
# FileNames is held against what a real Windows Server 2025 and a macOS 15 printed, in onwindows and onmac.
# OpenFiles and Winsock are held against what a real Windows 11 printed, in onwindows; nothing makes those files here.
java -cp classes Mapped "$(mktemp)" > Mapped.expected
java -cp classes Links "$(mktemp -d)" > Links.expected
# These three are for machines without IPv6.
for g in Sockets Web Begun; do java -Djava.net.preferIPv4Stack=true -cp classes $g > $g.expected 2>&1; done
(ulimit -n 64; java -Djava.net.preferIPv4Stack=true -cp classes OpenLimit > OpenLimit.expected 2>&1)
# By an ordinary user, whom rights bind, and who can have as many files open as the model lets a process have.
(ulimit -n 1024; setpriv --reuid=65534 --regid=65534 --clear-groups "$(which java)" -cp classes Edges > Edges.expected 2>&1)
# Its answers are those of the interpreter, whose frames hold their objects to the end, and of a collector that stops the
# program for all of a collection.
java -Xint -XX:+UseSerialGC -cp classes Cleared > Cleared.expected
java -cp classes LoaderLeaks > LoaderLeaks.expected
java -Xmx64m -XX:MaxDirectMemorySize=2m -cp classes Heaps > Heaps.expected
java -Xmx4g -XX:+UseG1GC -cp classes SoftLimit > SoftLimit.expected
# Which operand's bits a result keeps is the interpreter's way on x86-64: compiled code can have them the other way round.
java -Xint -cp classes Nans > Nans.expected
java -Xint -cp classes Remainders > Remainders.expected
java -Xint -Dstdout.encoding=UTF-8 -cp classes Odd > Odd.expected
java -cp classes Sums > Sums.expected
java -cp classes MissingTypes > MissingTypes.expected
java -cp classes SuperCalls > SuperCalls.expected
java -cp classes Scans > Scans.expected
# The trace of an exception that compiled code throws again and again can be left out.
java -Xint -cp classes Calculates > Calculates.expected
java -cp classes Coders > Coders.expected
java -cp classes Coders ciphers > Coders-ciphers.expected
java -cp classes Coders curve > Coders-curve.expected
# The test gives it the same heap, and a stack of some depth: that isn't promised, so nothing of it is printed.
java -Xint -Xmx8m -XX:+UseSerialGC -cp classes Limits > Limits.expected 2>&1
for g in Scoped Previewed Tasks; do java --enable-preview -cp classes $g > $g.expected; done
java -XX:TieredStopAtLevel=0 -cp classes Traces > Traces.expected 2>&1 || true
java -cp classes Ends > Ends.expected 2>&1 || true
# The ways in which a program can begin.
sh mains/build.sh
# With each collector. `pools/build.sh` has the options.
sh pools/build.sh
# The classes under bytecodes/classes/programs aren't made here: see its README.
javac -g:lines -cp bytecodes/classes -d bytecodes/classes bytecodes/Each.java bytecodes/Twice.java
java -Dstdout.encoding=UTF-8 -cp bytecodes/classes Each > bytecodes/Each.expected
# What one for 32-bit x86 says, if `JDK21_32` says where it is.
if [ -n "$JDK21_32" ]; then
  for g in Layout Carried Bits; do
    "$JDK21_32/bin/java" $inside -Dstdout.encoding=UTF-8 -cp classes $g > on32/$g.expected 2>&1
  done
fi
# What a real JDK 25 says of the same classes, if there is one and it says something else.
j25=${JDK25:-/usr/lib/jvm/java-25-openjdk-amd64}
if [ -x "$j25/bin/java" ]; then
  for g in Layout Loads Paths Reflects Walks Zips Owned Resumes Carried; do
    "$j25/bin/java" $inside -Dstdout.encoding=UTF-8 -cp classes $g > on25/$g.expected 2>&1
  done
  (ulimit -n 1024; setpriv --reuid=65534 --regid=65534 --clear-groups "$j25/bin/java" -cp classes Edges > on25/Edges.expected 2>&1)
  # A class file with 21's preview features runs on 21 alone.
  "$j25/bin/javac" -g:lines -d on25/classes preview/Arenas.java
  # What is only in the class library of 25.
  "$j25/bin/javac" -g:lines -d on25/classes only25/*.java
  for g in LinksC BlocksOfAnySize; do "$j25/bin/java" --enable-native-access=ALL-UNNAMED -cp on25/classes $g > on25/$g.expected; done
  JAVA_HOME=$j25 python3 terminals.py TerminalCalls > on25/TerminalCalls.expected
  # And with those of 25.
  "$j25/bin/javac" --enable-preview --release 25 -g:lines -d on25/classes preview25/*.java
  for g in Joined Stable Primitives; do
    "$j25/bin/java" --enable-preview -cp on25/classes $g > on25/$g.expected 2>&1
  done
  "$j25/bin/java" -Djava.net.preferIPv4Stack=true -cp classes Sockets > on25/Sockets.expected 2>&1
fi
# The next JDK, with the preview features that it has.
if [ -n "$JDK28" ]; then
  "$JDK28/bin/javac" --enable-preview --release 28 -g:lines -d on28/classes preview28/*.java
  for g in Values ValuesSwapped ValueFiles ValuesCompiled; do
    "$JDK28/bin/java" --enable-preview -cp on28/classes $g > on28/$g.expected 2>&1
  done
  "$JDK28/bin/java" -Xmx4g -XX:+UseG1GC -cp classes SoftLimit > on28/SoftLimit.expected
  "$JDK28/bin/java" --add-modules jdk.incubator.vector -cp classes Vectors 2>/dev/null > on28/Vectors.expected
  "$JDK28/bin/java" -cp classes ClassFlags > on28/ClassFlags.expected 2>&1
  "$JDK28/bin/java" -cp classes ThreadDumps > on28/ThreadDumps.expected
fi
[ -z "$SEMERU21" ] || "$SEMERU21/bin/java" -Xdump:none -cp classes ClassFlags > openj9/semeru/ClassFlags.expected 2>&1
# What a JVM lets a program do and refuses, on each that is there.
refusals() {
  for g in $3; do "$1/bin/java" $4 -cp classes $g 2>&1 | grep -v '^WARNING' > $2$g.expected; done
}
here=$(dirname "$(dirname "$(readlink -f "$(which java)")")")
refusals "$here" "" "Privileges Assertions TakesAny Hides Toolbox ClassNames Listed PartsOfArrays Described AbstractSpecial JavaCommand WrongFiles Enclosed ByInterfaces Zones NoDevices OfTheLocale AskedOnce"
refusals "$here" "" Unprivileged -Djava.security.manager=allow
refusals "$here" "" Uncompact "--add-opens=java.base/java.lang=ALL-UNNAMED -XX:-CompactStrings --finalization=disabled"
apart="$inside --add-opens java.base/java.lang=ALL-UNNAMED -XX:-RestrictContended"
refusals "$here" "" KeptApart "$apart"
[ -z "$JDK28" ] || refusals "$JDK28" on28/ KeptApart "$apart"
[ -z "$SEMERU21" ] || refusals "$SEMERU21" openj9/semeru/ KeptApart "$apart"
refusals "$here" "" Queued --finalization=disabled
[ -z "$j25" ] || refusals "$j25" on25/ "Privileges TakesAny Hides Listed"
[ -z "$JDK28" ] || refusals "$JDK28" on28/ "Hides ClassNames Listed Described"
[ -z "$SEMERU21" ] || refusals "$SEMERU21" openj9/semeru/ "Assertions TakesAny Hides ClassNames PartsOfArrays Described AbstractSpecial JavaCommand WrongFiles Enclosed ByInterfaces AskedOnce"
[ -z "$SEMERU21" ] || refusals "$SEMERU21" openj9/semeru/ Unprivileged -Djava.security.manager=allow
[ -z "$SEMERU21" ] || refusals "$SEMERU21" openj9/semeru/ Queued --finalization=disabled
[ -z "$SEMERU25" ] || refusals "$SEMERU25" openj9/semeru/25/ "Hides ClassNames Listed"
# A program and classes that have changed since it was compiled.
sh changed/build.sh
# What was null, with the names of the locals and without.
sh nulls/build.sh
# On OpenJ9.
sh openj9/build.sh
# Programs in jars.
sh jars/build.sh
# Java agents.
sh agents/build.sh
