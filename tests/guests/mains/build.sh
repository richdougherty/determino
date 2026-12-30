#!/bin/sh
# The ways in which a program can begin, and what a real JDK 25 does with each. Then main classes that can't be loaded,
# on the JDK of JAVA_HOME and on a Semeru.
cd "$(dirname "$0")"
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
says() { # java, folder, classes
  j=$1 d=$2; shift 2
  for c; do echo "== $c"; "$j/bin/java" -cp "$d" "$c" 2>&1; done
}
j25=${JDK25:-/usr/lib/jvm/java-25-openjdk-amd64}
if [ -x "$j25/bin/javac" ]; then
  "$j25/bin/javac" -g:lines -d classes Mains.java
  says "$j25" classes Bare Shared Told Both Inherits Face Ordered ThrowsInMain ThrowsBefore Hidden Answers NeedsMore \
    HiddenConstructor Abstract 'Outer$Inner' None > Mains.expected
fi
"$JAVA_HOME/bin/javac" -g:lines -d unloadable Orphan.java
rm unloadable/Gone.class
head -c 60 unloadable/Orphan.class > unloadable/Short.class
printf 'not a class file' > unloadable/Junk.class
cp unloadable/Orphan.class unloadable/Renamed.class
all="Nowhere no.such.Name Orphan Short Junk Renamed"
says "$JAVA_HOME" unloadable $all > Unloadable.expected
[ -x "$SEMERU21/bin/java" ] && says "$SEMERU21" unloadable $all > Unloadable.openj9.expected
