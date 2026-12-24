#!/bin/sh
# Looks for outcomes this machine's JVM gives and determino's models don't: random small programs, run by both.
#
#   scripts/litmus-on-jvm.sh [programs] [seed] [milliseconds each] [locks]
#
# "locks": only programs with a lock. Needs a compiled checkout (mvn test-compile) and cores to itself; about 2 s a program.
# GAP: the model hasn't the outcome (a search of every run). NOT FOUND: the search was cut off, so it says nothing of the model.
# To try harder, overnight say: LITMUS_OPTS="-Dlitmus.bound=8 -Dlitmus.seconds=1800".
# Exits with 1 if it found a gap, or an outcome that the JMM forbids; see JvmLitmus.
cd "$(dirname "$0")/.." || exit 2
[ -d determino-core/target/test-classes ] || { echo "$0: compile first: mvn -pl determino-core -am test-compile" >&2; exit 2; }
CP=target/litmus-on-jvm.classpath
mkdir -p target
# Windows (Git Bash): Java's class path is joined with ';', and Maven wants a path it can read (C:/..., not /c/...).
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';'; HERE=$(pwd -W) ;; *) S=':'; HERE=$PWD ;; esac
[ -s "$CP" ] || mvn -q $MAVEN_FLAGS -pl determino-core -am test-compile dependency:build-classpath -Dmdep.outputFile="$HERE/$CP" || exit 2
exec java $LITMUS_OPTS --enable-native-access=ALL-UNNAMED -XX:+EnableDynamicAgentLoading \
  -cp "determino-core/target/test-classes${S}determino-core/target/classes${S}determino-engine/target/classes${S}$(cat "$CP")" \
  nz.rd.determino.litmus.JvmLitmus "$@"
