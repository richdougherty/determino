"""python3 -m determino.java: the `java` command, in a world. It takes the same words, prints what the program prints and ends with
its status. Unlike `java` it also ends when all threads wait for each other, and says where they stand."""
from __future__ import annotations

import argparse
import glob
import io
import os
import pathlib
import sys
from typing import Optional

from . import Machine, NotModelled, World

#: These have what they are about in the next word.
WITH_A_WORD = ("--add-exports", "--add-opens", "--add-reads", "--add-modules")
#: So many steps, and then what was printed is shown.
SLICE = 5_000_000
#: The program's status when nothing more can happen, and when it comes to what determino doesn't have.
STUCK, NOT_MODELLED = 3, 4


class Command:
    """What a command line of `java` says."""

    def __init__(self, words: list[str]):
        self.path = os.environ.get("CLASSPATH") or "."
        self.options: list[str] = []
        self.is_jar = False
        left = iter(words)

        def value(word: str) -> str:
            for v in left:
                return v
            raise ValueError(f"{word} has to say more")

        self.main = ""
        for word in left:
            if word in ("-cp", "-classpath", "--class-path"):
                self.path = value(word)
            elif word.startswith("--class-path="):
                self.path = word.split("=", 1)[1]
            elif word == "-jar":
                self.main, self.is_jar = value(word), True
            elif word in WITH_A_WORD:
                self.options.append(f"{word}={value(word)}")
            elif word in ("-m", "--module", "-p", "--module-path") or word.startswith(("--module=", "--module-path=", "@")):
                raise ValueError(f"{word}: a program that is a module, and files with options, can't be started so")
            elif word.startswith("-"):
                self.options.append(word)
            else:
                self.main = word
            if self.main:
                break
        if not self.main:
            raise ValueError("no main class, and no -jar")
        self.arguments = list(left)

    @property
    def files(self) -> str:
        """What there is of the class path here."""
        if self.is_jar:
            return self.main
        parts: list[str] = []
        for part in filter(None, self.path.split(os.pathsep)):
            is_all = part == "*" or part.endswith(("/*", os.sep + "*"))
            parts += sorted(glob.glob(glob.escape(part[:-1]) + "*.[jJ][aA][rR]")) if is_all else [part]
        return os.pathsep.join(p for p in parts if os.path.exists(p))


def tells(machine: Machine, steps: int) -> str:
    """Where each thread stands that still waits."""
    lines = [f"determino: after {steps} steps nothing more can happen, and the program hasn't ended"]
    for t in machine.threads:
        # What the JVM does between the program's calls is left out.
        calls = [] if t.is_gone else [str(call) for call in t.calls if not str(call).startswith("the JVM")]
        if calls:
            lines += [f'"{t.name}"', *(f"    at {call}" for call in calls)]
    return "\n".join(lines)


def goes(world: World, machine: Machine, turn: int, most: Optional[int]) -> int:
    told = steps = 0
    status = None
    while True:
        try:
            ended = world.run(most=min(SLICE, (most or SLICE + steps) - steps), turn=turn)
        except NotModelled as e:
            ended, status = None, NOT_MODELLED
            why = f"determino: not modelled: {e}"
        console = machine.console
        print(console[told:], end="", flush=True)
        told = len(console)
        if ended is None:
            break
        steps += ended.steps
        status = machine.processes[0].status
        if status is not None:
            return status
        if ended.why == "rests":
            status, why = STUCK, tells(machine, steps)
            break
        if most and steps >= most:
            status, why = STUCK, f"determino: not at its end after {steps} steps"
            break
    print(why, file=sys.stderr)
    return status


def main(args: Optional[list[str]] = None) -> int:
    p = argparse.ArgumentParser(prog="determino-java", usage="determino-java [OF DETERMINO...] [OF JAVA...] MAIN | -jar JAR [ARGUMENT...]",
                                description="Runs a Java program as `java` does, in a world of its own.", allow_abbrev=False)
    p.add_argument("--memory", default="plain", help="plain, x86, arm and others: which orders of loads and stores there can be")
    p.add_argument("--jdk", help="the directory of a JDK from 21 on; JAVA_HOME's if not said")
    p.add_argument("--jvm", default="hotspot", help="hotspot, or openj9 for its rules")
    p.add_argument("--seed", type=int, help="of random numbers, identity hashes and the like")
    p.add_argument("--turn", type=int, default=10_000, help="so many steps a thread does before the next has its turn")
    p.add_argument("--most", type=int, help="so many steps, and then it is stopped")
    p.add_argument("--input", metavar="FILE", help="what is typed at its console")
    p.add_argument("--file", action="append", default=[], metavar="FILE", help="put on its disk, by the same name")
    p.add_argument("--save", metavar="FILE", help="the whole run, for `python3 -m determino --load FILE`, also if it fails")
    words = sys.argv[1:] if args is None else args
    # Each of ours has a word after it. From the first other on they are those of `java`, which begin with a hyphen, too.
    ours = 0
    while ours < len(words) and words[ours].split("=")[0] in p._option_string_actions:
        ours += 1 if "=" in words[ours] or words[ours] in ("-h", "--help") else 2
    a = p.parse_args(words[:ours])
    for out in (sys.stdout, sys.stderr):
        if isinstance(out, io.TextIOWrapper):
            out.reconfigure(errors="backslashreplace")
    try:
        command = Command(words[ours:])
        if a.save and any(pathlib.Path(p).resolve() in pathlib.Path(a.save).resolve().parents for p in command.files.split(os.pathsep)):
            raise ValueError(f"--save {a.save}: that is on the class path, where the next run would read it")
        world = World()
        machine = world.java(command.files, "" if command.is_jar else command.main, memory=a.memory, jdk=a.jdk, jvm=a.jvm, seed=a.seed,
                             options=command.options, arguments=command.arguments, pace=10)
        for name in a.file:
            with open(name, "rb") as f:
                machine.put(name.replace(os.sep, "/"), f.read())
        if a.input:
            with open(a.input, encoding="utf-8") as typed:
                machine.type(typed.read())
    except (ValueError, OSError) as e:
        print(f"determino-java: {e}", file=sys.stderr)
        return 2
    world.history = bool(a.save)
    status = goes(world, machine, a.turn, a.most)
    if a.save:
        world.save(a.save)
    return status


if __name__ == "__main__":
    sys.exit(main())
