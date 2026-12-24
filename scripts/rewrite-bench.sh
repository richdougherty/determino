#!/bin/sh
# Rewriting's cost (RewriteBench): RewrittenBytesTest's classes rewritten round after round in one JVM; prints the
# median time and allocation and a digest of the output (unchanged by a change that keeps the bytes).
#
#   scripts/rewrite-bench.sh [rounds [warm-up]]        # builds determino-core's test classes first
#   JFR=out.jfr scripts/rewrite-bench.sh 10            # also records a JFR profile (scripts/jfr-rewrite.py reads it)
#   NOBUILD=1 scripts/rewrite-bench.sh                 # as built
set -e
cd "${ROOT:-$(dirname "$0")/..}"
if [ -z "$NOBUILD" ]; then
  mvn -q -B -o test-compile -pl determino-core
fi
CP_FILE=determino-core/target/bench-classpath.txt
if [ ! -s "$CP_FILE" ] || [ determino-core/pom.xml -nt "$CP_FILE" ]; then
  mvn -q -B dependency:build-classpath -pl determino-core -Dmdep.outputFile=target/bench-classpath.txt -Dmdep.includeScope=test
fi
CP="determino-core/target/test-classes:determino-core/target/classes:$(cat "$CP_FILE")"
OPTS="-XX:+EnableDynamicAgentLoading"
if [ -n "$JFR" ]; then
  OPTS="$OPTS -XX:StartFlightRecording=filename=$JFR,settings=profile"
fi
exec java $OPTS -cp "$CP" nz.rd.determino.internal.sandbox.RewriteBench "$@"
