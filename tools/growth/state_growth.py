"""Which lists, maps and byte strings of a world's state grow while a program goes on.

    python3 tools/growth/state_growth.py [--steps 20000000] [--memory x86] [--all] CLASS [ARGUMENT...]

Runs the class from tests/guests/classes, and counts what the state holds several times, the same number of steps
apart. It prints each place whose count went up every time (GROWS), with the counts, and fails if there is one; and each
whose counts in the second half are all well above those of the first (more), which may be a slower growth.
A place is a path in `World.state` with `*` for a number or for the keys of a large map. With --all it prints every
place that held something, so that one sees what the program reached at all.

Needs determino's Python library."""

import argparse
import pathlib
import re
import sys

import determino

CLASSES = pathlib.Path(__file__).resolve().parent.parent.parent / "tests" / "guests" / "classes"
# Of a longer list or map so many entries are looked into.
SAMPLED = 4
# An object with more keys than this is a map, unless all of them look like fields.
FIELDS = 48


def counts(world: determino.World) -> dict:
    """The number of entries or bytes at each place, the largest where a place stands for several."""
    found: dict = {}

    def note(place: str, n: int) -> None:
        found[place] = max(found.get(place, 0), n)

    def walk(path: str, place: str) -> None:
        # A key that is empty or has a `/` can't stand in a path.
        if path.endswith("/") or "//" in path or place.count("/") > 40:
            return
        try:
            value = world.state(path, depth=1, limit=SAMPLED)
        except ValueError:
            return
        look(value, path, place)

    def look(value: object, path: str, place: str) -> None:
        if isinstance(value, dict) and "..." in value:
            n, unit = value["..."].split()[:2]
            note(f"{place} ({unit})", int(n.replace(",", "")))
            first = value.get("first")
            if isinstance(first, list):
                for i in range(len(first)):
                    walk(f"{path}/{i}", f"{place}/*")
            elif isinstance(first, dict):
                for key in first:
                    walk(f"{path}/{key}", f"{place}/*")
        elif isinstance(value, dict):
            is_map = bool(value) and not all(re.fullmatch(r"[a-z_][a-z0-9_]*|[A-Z][A-Za-z0-9]*", k) for k in value)
            is_map = is_map or len(value) > FIELDS and not all(re.fullmatch(r"[a-z_][a-z0-9_]*", k) for k in value)
            if is_map:
                note(f"{place} (entries)", len(value))
            for key in list(value)[: SAMPLED if is_map else None]:
                walk(f"{path}/{key}".lstrip("/"), f"{place}/*" if is_map else f"{place}/{key}")
        elif isinstance(value, list):
            note(f"{place} (entries)", len(value))
            for i in range(min(len(value), SAMPLED)):
                walk(f"{path}/{i}", f"{place}/*")
        elif isinstance(value, str) and len(value) >= 200:
            note(f"{place} (letters)", len(value))

    walk("", "")
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--steps", type=int, default=20_000_000, help="between two counts")
    parser.add_argument("--counts", type=int, default=6)
    parser.add_argument("--memory", default="x86")
    parser.add_argument("--all", action="store_true")
    parser.add_argument("main")
    parser.add_argument("arguments", nargs="*")
    args = parser.parse_args()
    world = determino.World()
    machine = world.java(str(CLASSES), args.main, arguments=args.arguments, memory=args.memory, options=["-Xmx8m"])
    taken = []
    for _ in range(args.counts + 1):
        world.run(max_steps=args.steps)
        taken.append(counts(world))
    del taken[0]
    if machine.console:
        print(machine.console[-300:])
    grew = 0
    for place in sorted(set().union(*taken)):
        each = [t.get(place, 0) for t in taken]
        if all(a < b for a, b in zip(each, each[1:])):
            grew += 1
            print(f"GROWS {place}: {' '.join(map(str, each))}")
        elif min(each[len(each) // 2 :]) > 1.5 * max(each[: len(each) // 2]):
            print(f"more  {place}: {' '.join(map(str, each))}")
        elif args.all:
            print(f"      {place}: {' '.join(map(str, each))}")
    print(f"{args.main} on {args.memory}: {grew} places grew over {args.counts * args.steps:,} steps")
    return 1 if grew else 0


if __name__ == "__main__":
    sys.exit(main())
