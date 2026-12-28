#!/bin/sh
# test.sh JAR [NAME...]: the tests of the Java binding with this jar, or only those of these names. Needs a JDK from 21 on in
# JAVA_HOME.
set -e
# On Windows: paths as Java knows them, and another sign between two of them.
at() { (cd "$1" && { pwd -W 2>/dev/null || pwd; }); }
case $(uname) in MINGW* | MSYS*) between=";" ;; *) between=: ;; esac
jar=$(at "$(dirname "$1")")/$(basename "$1")
shift
cd "$(dirname "$0")"
rm -rf target/tests
mkdir -p target/tests
javac -cp "$jar" -d target/tests src/test/java/WorldTest.java
java -Dguests="$(at ../tests/guests/classes)" -cp "$jar${between}target/tests" WorldTest "$@"
