#!/bin/sh
# Times a fixed search (SearchBench) and, with -p, profiles it with JDK Flight Recorder at 1 ms, then prints the
# hottest frames after start-up. For measuring a change to the engine or the sandbox before and after.
#
#   scripts/profile-search.sh                        # Litmus.ISA2_data under X86_64 and SEQUENTIAL, bound 3
#   scripts/profile-search.sh -p Litmus.WRC X86_64   # profile one search
#   scripts/profile-search.sh -a Litmus.WRC X86_64   # where it allocates (jdk.ObjectAllocationSample, by weight)
#   BENCH_REPEAT=3 scripts/profile-search.sh         # repeat, to see past start-up
set -e
cd "$(dirname "$0")/.."
PROFILE=
ALLOC=
if [ "$1" = "-p" ]; then PROFILE=1; shift; fi
if [ "$1" = "-a" ]; then PROFILE=1; ALLOC=1; shift; fi
TESTS=${1:-Litmus.ISA2_data}
MODELS=${2:-X86_64,SEQUENTIAL}
OUT=${TMPDIR:-/tmp}/determino-bench
mkdir -p "$OUT"
ARGLINE=
if [ -n "$PROFILE" ]; then
  cat > "$OUT/fine.jfc" <<'JFC'
<?xml version="1.0" encoding="UTF-8"?>
<configuration version="2.0">
  <event name="jdk.ExecutionSample"><setting name="enabled">true</setting><setting name="period">1 ms</setting></event>
  <event name="jdk.ObjectAllocationSample"><setting name="enabled">true</setting><setting name="throttle">5000/s</setting><setting name="stackTrace">true</setting></event>
</configuration>
JFC
  ARGLINE="-DargLine=-XX:StartFlightRecording=filename=$OUT/bench.jfr,settings=$OUT/fine.jfc"
fi
mvn -q -o -pl determino-core -am test -Dtest=SearchBench -Dsurefire.failIfNoSpecifiedTests=false \
  -Dbench="$TESTS" -Dbench.models="$MODELS" -Dbench.repeat="${BENCH_REPEAT:-1}" -Dbench.threads="${BENCH_THREADS:-1}" \
  $ARGLINE | grep '^BENCH'
if [ -n "$PROFILE" ]; then
  # Deep stacks: with jfr's default of 5 frames, inclusive shares of deep callers (class loading) come out far too low.
  jfr print --stack-depth 128 --events jdk.ExecutionSample "$OUT/bench.jfr" > "$OUT/samples.txt" 2>/dev/null
  python3 "$(dirname "$0")/jfr-top.py" "$OUT/samples.txt"
fi
if [ -n "$ALLOC" ]; then
  jfr print --stack-depth 12 --events jdk.ObjectAllocationSample "$OUT/bench.jfr" > "$OUT/alloc.txt" 2>/dev/null
  python3 "$(dirname "$0")/jfr-alloc.py" "$OUT/alloc.txt"
fi
