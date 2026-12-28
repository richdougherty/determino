#!/bin/sh
# Makes the jars, and has a real JVM say what the programs in them print. Needs a JDK 21. tests/guests/build.sh calls it.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
javac -g:lines -d "$work/dep" dep/Where.java
javac -g:lines -d "$work/dep21" dep21/Where.java
javac -Xlint:-deprecation -nowarn -g:lines -cp "$work/dep" -d "$work/main" main/Main.java
echo 'Words beside a class.' > "$work/main/main/words.txt"
echo 'Words in the other jar.' > "$work/dep/dep/words.txt"
mkdir -p "$work/dep/META-INF/services" files/lib
echo dep.Where > "$work/dep/META-INF/services/java.lang.Runnable"
printf 'Main-Class: main.Main\nClass-Path: lib/dep.jar lib/absent.jar\nImplementation-Title: Jars\nImplementation-Version: 1.2\n' > "$work/main.txt"
printf 'Multi-Release: true\nImplementation-Title: Dependency\nSealed: true\n' > "$work/dep.txt"
date=2001-02-03T04:05:06Z
jar --create --date $date --file files/main.jar --manifest "$work/main.txt" -C "$work/main" .
jar --create --date $date --file files/lib/dep.jar --manifest "$work/dep.txt" -C "$work/dep" . --release 21 -C "$work/dep21" .
java -jar files/main.jar > Main.expected 2>&1 || true
