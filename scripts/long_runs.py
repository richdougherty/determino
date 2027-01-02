"""Runs a program that goes on for ever, and fails if it needs ever more of the host's memory or gets ever slower.

    python3 scripts/long_runs.py [--minutes 50] [MEMORY...]

The memories share the minutes. It needs determino's Python library, and prints a line for each tenth of a memory's time."""

import argparse
import pathlib
import resource
import sys
import time

import determino

CLASSES = pathlib.Path(__file__).resolve().parent.parent / "tests" / "guests" / "classes"
# As much more as the host's allocator and the program's own ups and downs may come to, in MB.
SPARE = 60


def resident() -> int:
    """What this process has in the computer's memory now, in MB."""
    with open("/proc/self/statm") as f:
        return int(f.read().split()[1]) * resource.getpagesize() >> 20


def goes_on(memory: str, seconds: float) -> bool:
    world = determino.World()
    machine = world.java(str(CLASSES), "GoesOn", memory=memory, options=["-Xmx8m"])
    each = []
    for part in range(10):
        began, rounds = time.monotonic(), machine.static_field("GoesOn.rounds") if part else 0
        while time.monotonic() < began + seconds / 10:
            # Long parts: at the end of each it looks whether a thread is in an endless loop, which takes time of its own.
            world.run(max_steps=20_000_000)
        now = machine.static_field("GoesOn.rounds")
        speed = (now - rounds) / (time.monotonic() - began)
        each.append((resident(), speed))
        print(f"{memory:8} {part + 1:2}/10: {each[-1][0]:6} MB, {speed:8.1f} rounds a second, at round {now}", flush=True)
        if machine.console:
            print(machine.console)
            return False
    # The first parts have the JVM's start, and the ring of everything that fills once.
    (first, quick), (last, slow) = each[3], each[9]
    is_good = last <= first + SPARE and slow >= quick / 2
    print(f"{memory:8} {'good' if is_good else 'BAD'}: {first} to {last} MB, {quick:.1f} to {slow:.1f} rounds a second", flush=True)
    return is_good


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--minutes", type=float, default=50)
    p.add_argument("memory", nargs="*", default=["plain", "x86", "arm", "power", "views"])
    a = p.parse_args()
    bad = [m for m in a.memory if not goes_on(m, 60 * a.minutes / len(a.memory))]
    print("failed: " + ", ".join(bad) if bad else "all good")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
