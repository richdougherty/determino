#!/bin/sh
# Makes the agent and the program whose classes it changes, and has a real JVM say what they print. Needs a JDK 21. tests/guests/build.sh calls it.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
mkdir -p files
javac -g:lines -d "$work/agent" Teller.java
javac -g:lines -cp "$work/agent" -d files Changing.java Kept.java Attaching.java OfTheJdks.java
version() { # NAME, and what sed does to Kept.java
  mkdir -p "$work/$1" "files/versions/$1"
  sed "$2" Kept.java > "$work/$1/Kept.java"
  javac -g:none -d "files/versions/$1" "$work/$1/Kept.java"
}
version old ''
version new 's/"old/"new/; s/the old/the new/; s/count = 7/count = 9/'
version method-more 's/^}$/private static void more() { } }/'
version method-less 's/String it()/String that()/; s/String that() {/String slow() {/; /String slow()/,/}/d'
version field-more 's/int own = 5;/int own = 5, more;/'
version other-super 's/extends Object/extends java.util.concurrent.atomic.AtomicBoolean/'
version interface-more 's/extends Object/implements java.io.Serializable/'
version class-final 's/^public class/public final class/'
version method-public 's/String it()/public String it()/'
date=2001-02-03T04:05:06Z
printf 'Premain-Class: Teller\nAgent-Class: Teller\nCan-Retransform-Classes: true\nCan-Redefine-Classes: true\n' > "$work/agent.txt"
jar --create --date $date --file files/agent.jar --manifest "$work/agent.txt" -C "$work/agent" .
javac -g:none -d "$work/boot" beside/Boot.java
jar --create --date $date --file files/versions/boot.jar -C "$work/boot" .
java -Xshare:off -javaagent:files/agent.jar=opts=1 -Dversions=files/versions -cp files Changing > Changing.expected 2>&1 || true
java -Xshare:off -javaagent:files/agent.jar=opts=1 -cp files OfTheJdks > OfTheJdks.expected 2>&1
# Without what HotSpot's own code says of its state, and with the jar where the machine has it.
java -Xshare:off -Djdk.attach.allowAttachSelf=true -cp files:files/versions/boot.jar Attaching files/agent.jar 2>&1 |
  sed '/ASSERTION FAILED/d; s/(\/.*agent.jar)/(\/app\/agent.jar)/' > Attaching.expected
# The agent that wraps native methods, without what HotSpot's debugging of its intrinsics says: with a prefix and a Boot-Class-Path, and once started by the program's own jar.
asm='--add-exports java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED'
javac -g:lines $asm -d "$work/wraps" Wraps.java
javac -g:lines -cp "$work/wraps" -d "$work/wrapped" Wrapped.java
{ printf 'Premain-Class: Wraps\nMain-Class: Wrapped\nCan-Set-Native-Method-Prefix: true\nCan-Retransform-Classes: true\n'
  printf 'Launcher-Agent-Class: Wraps\nBoot-Class-Path: absent.jar versions/bo%%6ft.jar\n'; } > "$work/wraps.txt"
jar --create --date $date --file files/wraps.jar --manifest "$work/wraps.txt" -C "$work/wraps" . -C "$work/wrapped" .
java -Xshare:off $asm -javaagent:files/wraps.jar=opts -cp files/wraps.jar Wrapped 2>&1 | sed '/^Method \[/d' > Wrapped.expected
java -Xshare:off $asm -jar files/wraps.jar 2>&1 | sed '/^Method \[/d' > WrappedByJar.expected
# The same on a real OpenJ9, whose folder the environment tells.
if [ -n "${SEMERU21:-}" ]; then
  "$SEMERU21/bin/java" -Xshareclasses:none -javaagent:files/agent.jar=opts=1 -Dversions=files/versions -cp files Changing > Changing.openj9.expected 2>&1 || true
fi
