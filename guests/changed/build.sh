#!/bin/sh
# Compiles `Changed` against one version of some classes, and then puts another in their place.
set -e
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
javac -g:lines -d classes before/Things.java Changed.java
after=$(mktemp -d)
javac -g:lines -d "$after" after/Things.java
cp "$after"/*.class classes/
java -Xint -cp classes Changed > Changed.expected 2>&1
j25=${JDK25:-/usr/lib/jvm/java-25-openjdk-amd64}
[ ! -x "$j25/bin/java" ] || "$j25/bin/java" -Xint -cp classes Changed > Changed.expected25 2>&1
