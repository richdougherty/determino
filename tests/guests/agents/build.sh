#!/bin/sh
# Makes the agent and the program whose classes it changes, and has a real JVM say what they print. Needs a JDK 21. tests/guests/build.sh calls it.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
mkdir -p files
# What a JDK 17 runs, too, is for that.
for17='--release 17'
javac $for17 -g:lines -d "$work/agent" Teller.java
javac $for17 -g:lines -cp "$work/agent" -d files Changing.java Kept.java Attaching.java Attaches.java
javac -g:lines -cp "$work/agent" -d files OfTheJdks.java Hidden.java
version() { # NAME, and what sed does to Kept.java
  mkdir -p "$work/$1" "files/versions/$1"
  sed "$2" Kept.java > "$work/$1/Kept.java"
  javac $for17 -g:none -d "files/versions/$1" "$work/$1/Kept.java"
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
printf 'Premain-Class: Hidden\n' > "$work/hidden.txt"
jar --create --date $date --file files/hidden.jar --manifest "$work/hidden.txt" -C files Hidden.class -C files 'Hidden$1.class'
javac $for17 -g:none -d "$work/boot" beside/Boot.java
jar --create --date $date --file files/versions/boot.jar -C "$work/boot" .
java -Xshare:off -javaagent:files/agent.jar=opts=1 -Dversions=files/versions -cp files Changing > Changing.expected 2>&1 || true
java -Xshare:off -javaagent:files/agent.jar=opts=1 -cp files OfTheJdks > OfTheJdks.expected 2>&1
# Without what the JDK's own code says of its state, with the jar where the machine has it, and without the numbers of ports.
attach() { # JAVA CLASS ARGUMENTS
  java=$1
  shift
  (cd files && "$java" -Djdk.attach.allowAttachSelf=true -cp .:versions/boot.jar "$@" 2>&1) |
    sed '/ASSERTION FAILED/d; s/(\/.*agent.jar)/(\/app\/agent.jar)/; s/portNumber: [0-9]*/portNumber: N/'
}
attach java Attaching agent.jar > Attaching.expected
attach java Attaches agent.jar versions/boot.jar > Attaches.expected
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
mkdir -p on-openj9
for v in 17 21 25; do
  eval "home=\${SEMERU$v:-}"
  [ -n "$home" ] || continue
  attach "$home/bin/java" Attaching agent.jar > on-openj9/Attaching-$v.expected
  attach "$home/bin/java" Attaches agent.jar versions/boot.jar > on-openj9/Attaches-$v.expected
done
# Only a JDK 25 loads that class then.
home=${JDK25:-/usr/lib/jvm/java-25-openjdk-amd64}
[ ! -d "$home" ] || (cd files && "$home/bin/java" -Xshare:off -javaagent:hidden.jar Hidden) > Hidden.expected
