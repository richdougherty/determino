"""Takes three small programs to their bugs in a world, and writes each schedule for a JVM without determino.

    python3 run.py FOLDER"""
import os
import pathlib
import subprocess
import sys

import breakpoints
import latches
from schedule import NotWritable, Schedule

import determino

HERE = pathlib.Path(__file__).parent
JAVA = HERE / "java"


def till(schedule):
    schedule.go("ann", "store Till.balance")
    schedule.finish("bob")
    schedule.finish("ann")


def counter(schedule):
    schedule.go("ann", "store Counter.count")
    schedule.go("ann", "store Counter.count")
    schedule.finish("bob")
    schedule.finish("ann")


def price(schedule):
    schedule.go("main", "Price.change")
    schedule.go("reader", "store Price.cached")
    schedule.release("main")
    schedule.passes("main", "Price.main:26")
    schedule.release("reader")


#: The program, the threads that are held from their beginnings, the schedule, and what the program should print.
EXAMPLES = [("shop.Till", ["ann", "bob"], till, "balance 15\n"),
            ("shop.Counter", ["ann", "bob"], counter, "count 5\n"),
            ("shop.Price", [], price, "price 12\n")]


def main(folder: pathlib.Path) -> None:
    javac = os.path.join(os.environ.get("JAVA_HOME", "/usr"), "bin", "javac")
    classes = folder / "classes"
    subprocess.run([javac, "-g", "-d", classes, *JAVA.glob("shop/*.java")], check=True)
    for program, threads, steer, right in EXAMPLES:
        world = determino.World()
        world.java(str(classes), program)
        schedule = Schedule(world, *threads, main=program)
        steer(schedule)
        print(f"{program} prints {schedule.done().strip()!r} and should print {right.strip()!r}\n{schedule}")
        out = folder / program.rpartition(".")[2]
        out.mkdir(parents=True, exist_ok=True)
        files = {"Replay.java": breakpoints.write(schedule, right)}
        try:
            files |= latches.write(schedule, str(JAVA), right)
        except NotWritable as e:
            print(f"No latches: {e}")
        for name, text in files.items():
            (out / name).write_text(text, encoding="utf-8", newline="\n")
        print(f"Written: {', '.join(sorted(files))}\n")


if __name__ == "__main__":
    main(pathlib.Path(sys.argv[1]))
