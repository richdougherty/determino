"""Whether a program that does twice as much takes about twice as many of the host's instructions.

    python3 tools/growth/instructions.py [--most 2.6] CLASS N

Runs the class from tests/guests/classes with the argument N, 2N and 4N under valgrind's callgrind, and prints how
many instructions each run took. From N to 2N and from 2N to 4N the program's work doubles, so the second difference
is about twice the first if the cost of each thing doesn't depend on how many there are; it is about four times the
first if each costs as much as there are. Fails if it is more than --most times the first.

Counted instructions are the same on every run, so small numbers are enough: WakesMany 500 takes about a minute.

Needs valgrind, and determino's Python library."""

import argparse
import os
import pathlib
import subprocess
import sys
import tempfile

CLASSES = pathlib.Path(__file__).resolve().parent.parent.parent / "tests" / "guests" / "classes"


def child(main: str, argument: str) -> None:
    import determino

    world = determino.World()
    world.java(str(CLASSES), main, arguments=[argument])
    world.run()


def instructions(main: str, n: int) -> int:
    with tempfile.TemporaryDirectory() as directory:
        out = pathlib.Path(directory) / "callgrind.out"
        command = ["valgrind", "--tool=callgrind", f"--callgrind-out-file={out}", "--dump-instr=no", "--collect-jumps=no"]
        command += [sys.executable, __file__, "--child", main, str(n)]
        # The same order in Python's own tables each time, so that the counts are the same.
        done = subprocess.run(command, capture_output=True, text=True, env={**os.environ, "PYTHONHASHSEED": "0"})
        if done.returncode != 0:
            sys.exit(done.stderr[-2000:])
        for line in out.read_text().splitlines():
            if line.startswith(("summary:", "totals:")):
                return int(line.split()[1])
    sys.exit("callgrind gave no count")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--most", type=float, default=2.6)
    parser.add_argument("--child", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("main", metavar="CLASS")
    parser.add_argument("n", metavar="N")
    arguments = parser.parse_args()
    if arguments.child:
        child(arguments.main, arguments.n)
        return 0
    n = int(arguments.n)
    took = [instructions(arguments.main, k) for k in (n, 2 * n, 4 * n)]
    for k, count in zip((n, 2 * n, 4 * n), took):
        print(f"{arguments.main} {k}: {count:,} instructions")
    first, second = took[1] - took[0], took[2] - took[1]
    ratio = second / first if first > 0 else float("inf")
    print(f"from {2 * n} to {4 * n} it took {ratio:.2f} times as many more as from {n} to {2 * n}")
    return 1 if ratio > arguments.most else 0


if __name__ == "__main__":
    sys.exit(main())
