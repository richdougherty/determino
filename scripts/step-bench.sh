#!/bin/sh
# What a step costs in long runs with many threads (bench.StepBench): CPU time and allocation per step.
#
#   scripts/step-bench.sh [rounds [repeats]]           # builds the test classes first
#   BASE=../other-checkout scripts/step-bench.sh       # times that (built) checkout's determino, with this bench
#   JFR=out.jfr scripts/step-bench.sh                  # also records a JFR profile
set -e
cd "$(dirname "$0")/.."
[ -n "$NOBUILD" ] || mvn -q -B -o test-compile -pl determino-core -am
CP_FILE=determino-core/target/bench-classpath.txt
if [ ! -s "$CP_FILE" ] || [ determino-core/pom.xml -nt "$CP_FILE" ]; then
  mvn -q -B -o dependency:build-classpath -pl determino-core -Dmdep.outputFile=target/bench-classpath.txt -Dmdep.includeScope=test
fi
OF=${BASE:-.}
# The modules' own classes ahead of any installed jar of them.
CP="$OF/determino-core/target/classes:$OF/determino-engine/target/classes:$OF/determino-repro/target/classes:determino-core/target/test-classes:$(cat "$CP_FILE")"
OPTS="-XX:+EnableDynamicAgentLoading -XX:+UseSerialGC"
[ -z "$JFR" ] || OPTS="$OPTS -XX:StartFlightRecording=filename=$JFR,settings=profile"
exec java $OPTS -cp "$CP" bench.StepBench "$@"
