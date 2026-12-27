#!/bin/sh
# What a step, a copy and a comparison of a world cost in instructions, counted by Valgrind: the same on a busy machine
# as on an idle one. And the most memory that the process had. Not time: a cache miss counts no more than an addition.
# With a path it measures that build of `examples/speed` instead, to compare two.
set -e
cd "$(dirname "$0")/.."
of=${1:-target/release/examples/speed}
[ -n "$1" ] || cargo build --release --example speed 2>/dev/null
out=$(mktemp -d)
trap 'rm -r "$out"' EXIT
one() {
    valgrind --tool=cachegrind --cache-sim=no --cachegrind-out-file=/dev/null "$of" "$1" "$2" 2>&1 |
        sed -n 's/.*I *refs: *//p' | tr -d , > "$out/$1.$2"
}
# The start is in both numbers, so it is not in their difference.
for part in "steps 1000000" "copies 1000" "compares 1000"; do
    set -- $part
    one "$1" 0 &
    one "$1" "$2" &
done
wait
for part in "steps 1000000" "copies 1000" "compares 1000"; do
    set -- $part
    echo "$1: $((($(cat "$out/$1.$2") - $(cat "$out/$1.0")) / $2)) instructions each"
done
echo "the JDK's start and 10,000 steps: $(cat "$out/copies.0") instructions"
echo "peak memory: $("$of" steps 1000000 | tr -s '\t ' ' ')"
