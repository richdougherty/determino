"""Writes a schedule as one Java file that starts the unchanged program in a JVM of its own and steers it with breakpoints (JDI, the interface
that Java debuggers use). `Replay.java` beside this file is what it writes, with an empty schedule."""
from __future__ import annotations

import json
import pathlib
from typing import Optional

from ._schedule import Schedule

ENGINE = pathlib.Path(__file__).with_name("Replay.java")
BEGIN, END = "    // The schedule.\n", "    // The end of the schedule.\n"


def write(schedule: Schedule, right: Optional[str] = None, output_contains: Optional[str] = None) -> str:
    """The Java file.

    right: what the program should have printed, if this schedule shows a bug.
    output_contains: a part of the console that shows the bug, for a program that also prints what differs from run to run, such as the time of day.
        Without it, the whole console is compared."""
    if schedule.console is None:
        raise ValueError("call schedule.complete() first")
    if output_contains is not None and output_contains not in schedule.console:
        raise ValueError(f"the program didn't print {output_contains!r}")
    steps = []
    for number, step in enumerate(schedule.steps, 1):
        p = step.place
        where = f", {json.dumps(p.class_name)}, {json.dumps(p.method)}, {json.dumps(p.descriptor)}, {p.bytecode}, {step.times}" if p else ""
        steps.append(f"        // {number}. {step}\n        new Step(Kind.{step.kind.name}, {json.dumps(step.thread)}{where})")
    listed = ",\n".join(steps)
    engine = ENGINE.read_text(encoding="utf-8")
    head, rest = engine.split(BEGIN)
    return head + BEGIN + f'''\
    static final String MAIN = {json.dumps(" ".join([schedule.main, *schedule.arguments]))};
    static final Set<String> THREADS = Set.of({", ".join(map(json.dumps, schedule.names))});
    static final List<Step> STEPS = List.of(
{listed});
    static final String PRINTED = {json.dumps(schedule.console if output_contains is None else output_contains)};
    static final boolean STUCK = {json.dumps(schedule.is_stuck)};
    static final boolean WHOLE = {json.dumps(output_contains is None)};
    static final String RIGHT = {json.dumps(right)};
''' + END + rest.split(END)[1]
