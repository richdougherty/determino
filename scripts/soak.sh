#!/bin/sh
# The soak tests (SoakTest): far more random runs of the programs that must not fail, under every weak
# memory model. Not part of the normal build (it takes a long while); run it after changing the
# memory models, the rewriter or the engine, and now and then anyway.
#
#   scripts/soak.sh            # everything tagged "soak"
#   scripts/soak.sh catalogue  # just the soak tests whose names contain "catalogue"
set -e
cd "$(dirname "$0")/.."
ARGS="-B -Psoak test"
case "$1" in
  -*) echo "$0: takes part of a test's name, not an option ($1): no test would run. For options: mvn -Psoak test $*" >&2; exit 2 ;;
esac
if [ -n "$1" ]; then
  if ! grep -q "void [A-Za-z0-9_]*$1" determino-core/src/test/java/nz/rd/determino/SoakTest.java; then
    echo "$0: no soak test's name contains '$1'" >&2
    exit 2
  fi
  exec mvn $ARGS -Dtest="SoakTest#*$1*" -Dsurefire.failIfNoSpecifiedTests=false
fi
exec mvn $ARGS
