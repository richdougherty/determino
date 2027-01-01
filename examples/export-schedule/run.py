"""Takes four small programs to their bugs in a world, and writes each schedule for a JVM without determino.

    python3 run.py FOLDER"""
import os
import pathlib
import subprocess
import sys

import determino
from determino import NotExportable, Schedule

HERE = pathlib.Path(__file__).parent
JAVA = HERE / "java"


def till(schedule):
    schedule.run_to("ann", "store Till.balance")
    schedule.run_to_end("bob")
    schedule.run_to_end("ann")


def counter(schedule):
    schedule.run_to("ann", "store Counter.count")
    schedule.run_to("ann", "store Counter.count")
    schedule.run_to_end("bob")
    schedule.run_to_end("ann")


def price(schedule):
    schedule.run_to("main", "Price.change")
    schedule.run_to("reader", "store Price.cached")
    schedule.release("main")
    schedule.wait_for("main", "Price.main:26")
    schedule.release("reader")


def transfer(schedule):
    schedule.run_to("ann", "Transfer.move:10")
    schedule.run_until_blocked("bob")
    schedule.run_until_blocked("ann")


#: The program, the threads that are held from their beginnings, the schedule, and what the program should print.
EXAMPLES = [("shop.Till", ["ann", "bob"], till, "balance 15\n"),
            ("shop.Counter", ["ann", "bob"], counter, "count 5\n"),
            ("shop.Price", [], price, "price 12\n"),
            ("shop.Transfer", ["ann", "bob"], transfer, "left 95, right 105\n")]


def main(folder: pathlib.Path) -> None:
    javac = os.path.join(os.environ.get("JAVA_HOME", "/usr"), "bin", "javac")
    classes = folder / "classes"
    subprocess.run([javac, "-g", "-d", classes, *JAVA.glob("shop/*.java")], check=True)
    for program, threads, steer, right in EXAMPLES:
        world = determino.World()
        world.java(str(classes), program)
        schedule = Schedule(world, *threads, main=program)
        steer(schedule)
        printed = schedule.complete().strip()
        print(f"{program} {'never ends' if schedule.is_stuck else f'prints {printed!r}'} and should print {right.strip()!r}\n{schedule}")
        out = folder / program.rpartition(".")[2]
        out.mkdir(parents=True, exist_ok=True)
        files = {"Replay.java": schedule.to_jdi(right)}
        try:
            files |= schedule.to_latches(str(JAVA), right)
        except NotExportable as e:
            print(f"No latches: {e}")
        for name, text in files.items():
            (out / name).write_text(text, encoding="utf-8", newline="\n")
        print(f"Written: {', '.join(sorted(files))}\n")


if __name__ == "__main__":
    main(pathlib.Path(sys.argv[1]))
