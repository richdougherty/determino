#!/bin/sh
# A/B for the rewriter's cost: RewriteBench from two checkouts, alternately, N times each (default 3), so that
# load on a shared machine falls on both alike. Both must be built (test-compile); prints each run's medians.
#
#   scripts/rewrite-ab.sh /path/to/base-checkout [N [mode]]     # B is this checkout
set -e
A="$1"; N="${2:-3}"; MODE="${3:-both}"
B="$(cd "$(dirname "$0")/.." && pwd)"
for i in $(seq "$N"); do
  for side in A B; do
    if [ $side = A ]; then dir="$A"; else dir="$B"; fi
    (ROOT="$dir" NOBUILD=1 "$B/scripts/rewrite-bench.sh" 8 3 "$MODE" 2>&1 | grep median | sed "s/^/$side /")
  done
done
