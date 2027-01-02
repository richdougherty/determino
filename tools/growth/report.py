#!/usr/bin/env python3
"""The numbers of a build for long runs, in one file: what grew in the state, and what the work costs.

Runs a fixed set of guests: each of the first kind for many steps, counting what every place of `World.state` holds
(see `state_growth.py`), and each of the second kind with N, 2N and 4N of something under callgrind (see
`instructions.py`). Writes `growth.json`. With `--against` the file of an earlier build it fails where this build
is worse: a place that grows and didn't, or more instructions for the same work.

    python3 tools/growth/report.py --out growth.json --against last/growth.json

It needs the Python library built from the same tree, and valgrind. About ten minutes on four cores.
"""

import argparse
import concurrent.futures
import json
import os
import pathlib
import resource
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent.parent / "python"))

# Guests that go on for ever and leave nothing behind: the arguments of each.
GOES_ON = [
    ("GoesOn", []),
    ("GoesOnWide", ["throws"]),
    ("GoesOnWide", ["files"]),
    ("GoesOnWide", ["channels"]),
    ("GoesOnWide", ["datagrams"]),
    ("GoesOnWide", ["virtual"]),
    ("GoesOnWide", ["timers"]),
    ("GoesOnWide", ["direct"]),
    ("GoesOnWide", ["locks"]),
    ("GoesOnWide", ["text"]),
    ("HashesGoOn", ["2000000000"]),
]
# Guests that do so much as their argument says, and the least of it.
COUNTED = [("WakesMany", 250), ("StartsMany", 2_000), ("InternsMany", 20_000), ("HashesGoOn", 50_000)]
# A heap so small that it is collected many times between two counts.
HEAP = "-Xmx2m"
STEPS, COUNTS = 20_000_000, 6
# Twice the work may cost so many times more, and a build so much more than the one before.
TWICE, MORE = 2.6, 1.05


def grows(main: str, arguments: list) -> dict:
    """In a process of its own: the places that grew, and the most memory that the process had."""
    code = "import json, sys, report; print(json.dumps(report.grows_here(sys.argv[1], sys.argv[2:])))"
    done = subprocess.run([sys.executable, "-c", code, main, *arguments], capture_output=True, text=True, cwd=HERE)
    if done.returncode != 0:
        sys.exit(f"{main} {arguments}: {done.stderr[-2000:]}")
    return json.loads(done.stdout.splitlines()[-1])


def grows_here(main: str, arguments: list) -> dict:
    import determino
    import state_growth

    world = determino.World()
    world.java(str(state_growth.CLASSES), main, arguments=arguments, memory="x86", options=[HEAP])
    taken = []
    for _ in range(COUNTS + 1):
        world.run(max_steps=STEPS)
        taken.append(state_growth.counts(world))
    del taken[0]
    places = sorted(set().union(*taken))
    each = {place: [t.get(place, 0) for t in taken] for place in places}
    grew = {place: counts for place, counts in each.items() if all(a < b for a, b in zip(counts, counts[1:]))}
    megabytes = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss // 1024
    return {"steps": STEPS * COUNTS, "grew": grew, "megabytes": megabytes}


def costs(main: str, n: int) -> dict:
    import instructions

    took = [instructions.instructions(main, k) for k in (n, 2 * n, 4 * n)]
    first, second = took[1] - took[0], took[2] - took[1]
    return {"n": n, "instructions": took, "each": (took[2] - took[0]) // (3 * n), "twice": round(second / max(first, 1), 2)}


def worse(new: dict, old: dict | None) -> list:
    """What this build does worse than an earlier one, a line for each; with none, what is wrong by itself."""
    found = []
    for guest, now in new["growth"].items():
        if old is None:
            break
        before = old.get("growth", {}).get(guest, {}).get("grew", {})
        found += [f"{guest}: {place} grows: {counts}" for place, counts in now["grew"].items() if place not in before]
    old = old or {}
    for guest, now in new["instructions"].items():
        before = old.get("instructions", {}).get(guest)
        if now["twice"] > TWICE:
            found.append(f"{guest}: twice the work costs {now['twice']} times more")
        if before and now["each"] > MORE * before["each"]:
            found.append(f"{guest}: {now['each']:,} instructions for each, {before['each']:,} before")
    if old.get("wasm") and new.get("wasm", 0) > MORE * old["wasm"]:
        found.append(f"the WebAssembly module has {new['wasm']:,} bytes, {old['wasm']:,} before")
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--out", default="growth.json")
    parser.add_argument("--against", help="the file of an earlier build")
    parser.add_argument("--wasm", help="the WebAssembly module of this build, for its size")
    parser.add_argument("--jobs", type=int, default=os.cpu_count() or 1)
    arguments = parser.parse_args()
    name = lambda main, rest: " ".join([main, *map(str, rest)])
    report: dict = {"growth": {}, "instructions": {}}
    if arguments.wasm:
        report["wasm"] = pathlib.Path(arguments.wasm).stat().st_size
    with concurrent.futures.ThreadPoolExecutor(arguments.jobs) as pool:
        growing = {name(main, rest): pool.submit(grows, main, rest) for main, rest in GOES_ON}
        counted = {name(main, []): pool.submit(costs, main, n) for main, n in COUNTED}
        report["growth"] = {guest: job.result() for guest, job in growing.items()}
        report["instructions"] = {guest: job.result() for guest, job in counted.items()}
    pathlib.Path(arguments.out).write_text(json.dumps(report, indent=1) + "\n")
    for guest, found in report["growth"].items():
        print(f"{guest}: {len(found['grew'])} places grew over {found['steps']:,} steps, {found['megabytes']} MB")
        for place, counts in found["grew"].items():
            print(f"  {place}: {' '.join(map(str, counts))}")
    for guest, found in report["instructions"].items():
        print(f"{guest}: {found['each']:,} instructions for each of {found['n']}, twice the work {found['twice']} times")
    old = json.loads(pathlib.Path(arguments.against).read_text()) if arguments.against else None
    found = worse(report, old)
    print("\n".join(found))
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
