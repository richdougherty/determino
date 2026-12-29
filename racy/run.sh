#!/bin/sh
# run.sh SEED ROUNDS [JVM OPTIONS...]: runs the 60 programs of racy/SEED on the JVM of JAVA_HOME, ROUNDS times each, and
# prints each outcome that was seen with its count. The class files are for Java 17.
set -e
seed=$1; rounds=$2; shift 2
here=$(cd "$(dirname "$0")" && pwd); work=$(mktemp -d)
"$JAVA_HOME/bin/javac" --release 17 -g:lines -d "$work" "$here/Shapes.java" "$here/$seed/Racy.java" "$here/Real.java"
echo "# $("$JAVA_HOME/bin/java" -version 2>&1 | tr '\n' ' ')"
echo "# options: $*; $(uname -m), $(nproc) processors; rounds $rounds"
"$JAVA_HOME/bin/java" "$@" -cp "$work" Real Racy 0 60 "$rounds"
