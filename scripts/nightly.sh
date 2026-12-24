#!/bin/sh
# What a nightly job runs, here or in CI (.github/workflows/soak.yml): the checks too slow for each change.
#
#   scripts/nightly.sh                  # all of them, one after another; goes on past one that fails
#   scripts/nightly.sh checked litmus   # just these
#
#   checked  the whole suite, where each run a search leaves out is made after all and must be one to leave out
#   soak     the soak tests (SoakTest), the same way
#   litmus   300 random small programs under each memory model, against its published axioms. The seed is the date's, so
#            each night has new programs; LITMUS_SEED=N and LITMUS_COUNT=N choose
#   effects  600 random small programs of calls into the JDK, each searched with and without leaving runs out, from a
#            seed the same way (EFFECTS_SEED, EFFECTS_COUNT); and everyday programs that are right, two departures deep
#
# Each one's log is target/nightly/NAME.log. Exits with 1 if any failed. MAVEN_FLAGS adds flags for Maven (-o, say).
cd "$(dirname "$0")/.." || exit 2
for name in "$@"; do
  case "$name" in
    checked | soak | litmus | effects) ;;
    *) echo "$0: no check named $name: checked, soak, litmus or effects" >&2; exit 2 ;;
  esac
done
[ $# -gt 0 ] || set -- checked soak litmus effects
SEED="${LITMUS_SEED:-$(date -u +%Y%m%d)}"
mkdir -p target/nightly
failed=0
for name in "$@"; do
  case "$name" in
    checked) flags="-Pchecked" ;;
    soak) flags="-Psoak,checked" ;;
    litmus)
      flags="-pl determino-core -am -Dtest=GeneratedLitmusTest -Dsurefire.failIfNoSpecifiedTests=false"
      flags="$flags -Dlitmus.seed=$SEED -Dlitmus.count=${LITMUS_COUNT:-300}"
      echo "litmus: seed $SEED"
      ;;
    effects)
      flags="-pl determino-core -am -Dtest=GeneratedEffectsTest,RightProgramsTest -Dsurefire.failIfNoSpecifiedTests=false"
      flags="$flags -Deffects.seed=${EFFECTS_SEED:-$SEED} -Deffects.count=${EFFECTS_COUNT:-600}"
      flags="$flags -Dright.bound=2 -Dright.runs=1500"
      echo "effects: seed ${EFFECTS_SEED:-$SEED}"
      ;;
  esac
  log="target/nightly/$name.log"
  start=$(date +%s)
  # Not "clean": it would delete the logs. $flags is several words.
  if mvn -B $MAVEN_FLAGS $flags test > "$log" 2>&1; then result=passed; else result=FAILED failed=1; fi
  tests=$(sed -nE 's/^.*Tests run: ([0-9]+), .*[0-9]$/\1/p' "$log" | awk '{ n += $1 } END { print n + 0 }')
  if [ "$tests" -eq 0 ]; then result="FAILED (no test ran)" failed=1; fi
  echo "$name: $result, $tests tests, $((($(date +%s) - start) / 60)) min, $log"
  [ "$result" = passed ] || grep -E '^\[ERROR\]   ' "$log" | head -20
done
exit $failed
