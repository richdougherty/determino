"""python3 -m determino.java: the `java` command. It takes the same arguments, has this computer's files, network, clock,
and terminal like `java`, and exits with the program's status. With `--isolated`, the program is in a world of its own
instead, and each run is the same. That mode also exits when all threads wait for each other, and reports where they
stand."""
from __future__ import annotations

import argparse
import glob
import io
import os
import pathlib
import re
import signal
import sys
from typing import Iterator, Optional

from . import Machine, NotModelled, World

#: These have what they are about in the next word.
WITH_A_WORD = ("--add-exports", "--add-opens", "--add-reads", "--add-modules")
#: So many steps, and then what was printed is shown.
SLICE = 5_000_000
#: The same for a run that is kept: to go back into it one of these has to be done again.
KEPT_SLICE = 1_000_000
#: The program's status when nothing more can happen, and when it comes to what determino doesn't have.
STUCK, NOT_MODELLED = 3, 4


class Command:
    """What a `java` command line specifies."""

    def __init__(self, words: list[str]):
        self.path = os.environ.get("CLASSPATH") or "."
        self.has_path = "CLASSPATH" in os.environ
        self.options: list[str] = []
        self.is_jar = self.is_module = False
        modules: Optional[str] = None
        all_words = Words(words)
        left = iter(all_words)

        def value(word: str) -> str:
            for v in left:
                return v
            raise ValueError(f"{word} requires an argument")

        self.main = ""
        for word in left:
            if word in ("-cp", "-classpath", "--class-path"):
                self.path, self.has_path = value(word), True
            elif word.startswith("--class-path="):
                self.path, self.has_path = word.split("=", 1)[1], True
            elif word == "-jar":
                self.main, self.is_jar = value(word), True
            elif word in WITH_A_WORD:
                self.options.append(f"{word}={value(word)}")
            elif word in ("-p", "--module-path"):
                modules = value(word)
            elif word.startswith("--module-path="):
                modules = word.split("=", 1)[1]
            elif word in ("-m", "--module"):
                self.main, self.is_module = value(word), True
            elif word.startswith("--module="):
                self.main, self.is_module = word.split("=", 1)[1], True
            elif word.startswith("-"):
                self.options.append(word)
            else:
                self.main = word
            if self.main:
                break
        if not self.main:
            raise ValueError("no main class, -jar, or -m specified")
        self.modules = modules
        if self.is_module:
            self.options.append(f"--module={self.main}")
        self.arguments = all_words.rest()

    @property
    def files(self) -> str:
        """The part of the class path given here."""
        if self.is_jar:
            return self.main
        if self.is_module and self.modules is None:
            raise ValueError(f"-m {self.main}: -p must specify the module path")
        if self.modules is not None and not self.is_module:
            raise ValueError("-p without -m is not yet supported with --isolated (cannot combine modules with a class path)")
        path = self.modules or self.path
        parts: list[str] = []
        for part in filter(None, path.split(os.pathsep)):
            is_all = part == "*" or part.endswith(("/*", os.sep + "*"))
            parts += sorted(glob.glob(glob.escape(part[:-1]) + "*.[jJ][aA][rR]")) if is_all else [part]
        there = [p for p in parts if os.path.exists(p)]
        if not there:
            raise ValueError(f"path not found: {path}")
        return os.pathsep.join(there)


class Words:
    """The words after `java`, replacing `@FILE` with the words from that file until the program is named."""

    def __init__(self, words: list[str]):
        self.left = [(w, True) for w in reversed(words)]

    def __iter__(self) -> Iterator[str]:
        while self.left:
            word, can_be_file = self.left.pop()
            if not can_be_file or not word.startswith("@"):
                yield word
            elif word.startswith("@@"):
                yield word[1:]
            else:
                with open(word[1:], encoding="utf-8") as f:
                    self.left += [(w, False) for w in reversed(in_a_file(f.read()))]

    def rest(self) -> list[str]:
        """The words for the program, as they appear there."""
        return [w for w, _ in reversed(self.left)]


def in_a_file(text: str) -> list[str]:
    """Words separated by blanks or newlines. Quotes keep blanks inside, a backslash inside quotes escapes the next
    character, and # starts a comment."""
    words = []
    for m in re.finditer(r"""#[^\n]*|((?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s"'])+)""", text, re.DOTALL):
        if m[1]:
            words.append(re.sub(r""""((?:\\.|[^"\\])*)"|'((?:\\.|[^'\\])*)'""",
                                lambda q: re.sub(r"\\(.)", r"\1", q[1] if q[1] is not None else q[2]), m[1], flags=re.DOTALL))
    return words


def stands(machine: Machine) -> str:
    """Where each thread stands."""
    lines = []
    for t in machine.threads:
        # What the JVM does between the program's calls is left out.
        calls = [] if t.is_gone else [str(call) for call in t.calls if not str(call).startswith("the JVM")]
        if calls:
            lines += [f'"{t.name}"', *(f"    at {call}" for call in calls)]
    return "\n".join(lines)


class Asked(Exception):
    """This program received a signal."""


class Signals:
    """Signals that this program receives. Each interrupts what is running with `Asked` and waits here."""

    def __init__(self) -> None:
        self.left: list[int] = []
        for name in ("SIGINT", "SIGTERM", "SIGHUP", "SIGQUIT"):
            if hasattr(signal, name):
                signal.signal(getattr(signal, name), self.comes)

    def comes(self, number: int, _: object) -> None:
        self.left.append(number)
        raise Asked()

    def tell(self, machine: Machine) -> None:
        while self.left:
            number = self.left.pop(0)
            if number == getattr(signal, "SIGQUIT", None):
                print(f"The threads:\n{stands(machine)}", flush=True)
            else:
                # The JVM is told, and goes on with its shutdown hooks if it has some.
                machine.world.step(f"signal {machine.number}/0/{number}")


def goes_outside(world: World, machine: Machine, turn: int, max_steps: Optional[int]) -> int:
    """Like `java`, it waits forever if nothing is happening: a signal can still arrive."""
    signals = Signals()
    steps = 0
    while True:
        try:
            signals.tell(machine)
            piece = KEPT_SLICE if world.history else SLICE
            ended = world.run(max_steps=min(piece, (max_steps or piece + steps) - steps), turn=turn)
            steps += ended.steps
            status = machine.processes[0].status
            if status is not None:
                return status
            if max_steps and steps >= max_steps:
                print(f"determino: did not finish after {steps} steps", file=sys.stderr)
                return STUCK
            if ended.reason == "rests":
                signal.pause()
        except Asked:
            pass
        except NotModelled as e:
            print(f"determino: not modelled: {e}", file=sys.stderr)
            return NOT_MODELLED


def goes(world: World, machine: Machine, turn: int, max_steps: Optional[int]) -> int:
    told = steps = 0
    while True:
        try:
            ended = world.run(max_steps=min(SLICE, (max_steps or SLICE + steps) - steps), turn=turn)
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
        if ended.reason == "rests":
            status = STUCK
            why = f"determino: after {steps} steps, nothing more can happen and the program has not ended\n{stands(machine)}"
            break
        if max_steps and steps >= max_steps:
            status, why = STUCK, f"determino: did not finish after {steps} steps"
            break
    print(why, file=sys.stderr)
    return status


def real(world: World, command: Command, a: argparse.Namespace) -> Machine:
    main = "" if command.is_jar or command.is_module else command.main
    # As `java` has it: no class path that nobody named beside a module.
    if command.modules is not None or command.is_module:
        command.options.insert(0, f"--module-path={command.modules or ''}")
    if command.is_module and not command.has_path:
        command.path = ""
    return world.real_java(command.main if command.is_jar else command.path, main, memory=a.memory, jdk=a.jdk, jvm=a.jvm, seed=a.seed,
                           options=command.options, arguments=command.arguments)


def main(args: Optional[list[str]] = None) -> int:
    p = argparse.ArgumentParser(prog="determino-java", usage="determino-java [OF DETERMINO...] [OF JAVA...] MAIN | -jar JAR [ARGUMENT...]",
                                description="Run a Java program like `java`: with the host's files, network, clock, and terminal, or in an isolated world.", allow_abbrev=False)
    p.add_argument("--isolated", action="store_true", help="run in an isolated, deterministic world; the next two options apply only in this mode")
    p.add_argument("--input", metavar="FILE", help="file to feed as standard input to the console")
    p.add_argument("--file", action="append", default=[], metavar="FILE", help="copy FILE into the isolated disk under the same name")
    p.add_argument("--save", metavar="FILE", help="save the entire run to FILE for `python3 -m determino --load FILE` (even on failure)")
    p.add_argument("--memory", default="plain", help="memory model controlling allowed load/store reorderings: plain, x86, arm, and others")
    p.add_argument("--jdk", help="path to a JDK (21 or newer); defaults to JAVA_HOME")
    p.add_argument("--jvm", default="hotspot", help="JVM implementation rules: hotspot or openj9")
    p.add_argument("--seed", type=int, help="seed for random numbers, identity hash codes, and similar values")
    p.add_argument("--turn", type=int, default=10_000, help="number of steps a thread runs before switching to the next thread")
    p.add_argument("--max-steps", type=int, help="maximum number of steps to run before stopping")
    words = sys.argv[1:] if args is None else args
    # Each of ours but two has a word after it. From the first other on they are those of `java`, which begin with a hyphen, too.
    ours = 0
    while ours < len(words) and words[ours].split("=")[0] in p._option_string_actions:
        ours += 1 if "=" in words[ours] or words[ours] in ("-h", "--help", "--isolated") else 2
    a = p.parse_args(words[:ours])
    is_real = not (a.isolated or a.input or a.file)
    for out in (sys.stdout, sys.stderr):
        if isinstance(out, io.TextIOWrapper):
            out.reconfigure(errors="backslashreplace")
    try:
        command = Command(words[ours:])
        if a.save and not is_real and any(pathlib.Path(p).resolve() in pathlib.Path(a.save).resolve().parents for p in command.files.split(os.pathsep)):
            raise ValueError(f"--save {a.save}: target path is on the class path and would be read by the next run")
        world = World()
        machine = real(world, command, a) if is_real else world.java(command.files, "" if command.is_jar or command.is_module else command.main, memory=a.memory, jdk=a.jdk, jvm=a.jvm, seed=a.seed,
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
    status = (goes_outside if is_real else goes)(world, machine, a.turn, a.max_steps)
    if a.save:
        world.save(a.save)
    return status


if __name__ == "__main__":
    sys.exit(main())
