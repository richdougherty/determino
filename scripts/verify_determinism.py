#!/usr/bin/env python3
"""verify_determinism.py record DIRECTORY | verify DIRECTORY

`record` runs some programs with random choices of every kind, and saves each run up to shortly before its end as a session, and the
world there. `verify`, on another computer, replays the sessions and compares the worlds they come to with the saved ones: a recording
replays the same whatever the operating system and processor. Both need the same build of the JDK as JAVA_HOME, and determino's
Python library on PYTHONPATH, of the same version, as no other reads the sessions."""

import json
import sys
from pathlib import Path

import determino

CLASSES = Path(__file__).resolve().parent.parent / "tests" / "guests" / "classes"
# Floating point, threads and monitors, files, sockets, tasks and timers, virtual threads; on each kind of memory.
PROGRAMS = [("FloatingPoint", "plain"), ("Pools", "x86"), ("Pools", "arm"), ("Journal", "power"), ("Sockets", "riscv"),
            ("Virtuals", "x86"), ("Virtuals", "arm")]
STEPS = 60_000_000
BEFORE_THE_END = 1000


def record(at: Path) -> None:
    at.mkdir(parents=True, exist_ok=True)
    for n, (program, memory) in enumerate(PROGRAMS):
        # Partial writes are legal, and not every one of these programs is made for them.
        policy = determino.Policy.chaos(n, transfers="full")
        start = determino.World()
        start.java(str(CLASSES), program, memory=memory)
        whole = start.copy()
        steps = whole.run(policy=policy, max_steps=STEPS).steps
        if whole.machines[0].processes[0].status != 0:
            sys.exit(f"{program} on {memory} has not ended normally: {whole.stop_reason()}")
        # Shortly before the end, as little is left to compare of a process that is gone.
        start.history = True
        start.run(policy=policy, max_steps=steps - BEFORE_THE_END)
        start.save(str(at / f"{program}-{memory}.session"))
        start.history = False
        start.save(str(at / f"{program}-{memory}.world"))
        print(f"{program} on {memory}: {steps - BEFORE_THE_END} steps, {len(start.machines[0].threads)} threads left")


def verify(at: Path) -> int:
    wrong = 0
    for session in sorted(at.glob("*.session")):
        # Loading it does all its steps again.
        again, end = determino.World.load(str(session)), determino.World.load(str(session.with_suffix(".world")))
        is_same = again.state_equals(end)
        print(f"{session.stem}: {'the same' if is_same else 'DIFFERS'}")
        if not is_same:
            wrong += 1
            print(json.dumps(again.machines[0].console[:2000]), json.dumps(end.machines[0].console[:2000]), sep="\n")
    return wrong


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] not in ("record", "verify"):
        sys.exit(__doc__)
    sys.exit(record(Path(sys.argv[2])) if sys.argv[1] == "record" else verify(Path(sys.argv[2])))
