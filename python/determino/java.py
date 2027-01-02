"""python3 -m determino.java: the `java` command. It takes the same arguments, has this computer's files, network, clock,
and terminal like `java`, and exits with the program's status. With `--isolated`, the program is in a world of its own
instead, and each run is the same. That mode also exits when all threads wait for each other, and reports where they
stand."""
from __future__ import annotations

import argparse
import glob
import os
import pathlib
import re
import signal
import sys
from typing import Iterator, Optional

from . import Machine, NativeMemoryError, NotModelled, World
from ._options import add_machine_options, print_any_letter

#: These have what they are about in the next word.
WITH_A_WORD = ("--add-exports", "--add-opens", "--add-reads", "--add-modules", "--enable-native-access", "--describe-module")
#: The JVM tells what these ask for, and runs no program.
TELLS = ("--version", "-help", "--help", "-h", "-?", "-X", "--help-extra", "--list-modules", "--describe-module")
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
        #: No program runs.
        self.only_tells = False
        #: The source file to compile and run.
        self.source = ""
        is_source = False
        for word in left:
            word = {"-d": "--describe-module"}.get(word, word)
            self.only_tells |= word.split("=")[0] in TELLS
            if word == "-version":
                # The words after it are never read.
                self.only_tells = True
                self.options.append(word)
                break
            elif word == "--source" or word.startswith("--source="):
                is_source = True
                self.options.append("-Djdk.internal.javac.source=" + (word.split("=", 1)[1] if "=" in word else value(word)))
            elif word in ("-cp", "-classpath", "--class-path"):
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
        if not self.main and not self.only_tells:
            raise ValueError("no main class, -jar, or -m specified")
        self.modules = modules
        if self.is_module:
            self.options.append(f"--module={self.main}")
        self.arguments = all_words.rest()
        if self.main and not self.is_jar and not self.is_module and (is_source or self.main.endswith(".java") and os.path.isfile(self.main)):
            self.source = self.main
            self.arguments.insert(0, self.main)
            self.options.append("--source-launcher")

    @property
    def main_class(self) -> str:
        """Empty if a JAR file or a module says which it is."""
        return "" if self.is_jar or self.is_module or self.source else self.main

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
                    self.left += [(w, False) for w in reversed(words_in(f.read()))]

    def rest(self) -> list[str]:
        """The words for the program, as they appear there."""
        return [w for w, _ in reversed(self.left)]


def words_in(text: str) -> list[str]:
    """Words separated by blanks or newlines. Quotes keep blanks inside, a backslash inside quotes escapes the next
    character, and # starts a comment."""
    words = []
    for m in re.finditer(r"""#[^\n]*|((?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s"'])+)""", text, re.DOTALL):
        if m[1]:
            words.append(re.sub(r""""((?:\\.|[^"\\])*)"|'((?:\\.|[^'\\])*)'""",
                                lambda q: re.sub(r"\\(.)", r"\1", q[1] if q[1] is not None else q[2]), m[1], flags=re.DOTALL))
    return words


def thread_dump(machine: Machine) -> str:
    """Where each thread stands."""
    lines = []
    for t in machine.threads:
        # What the JVM does between the program's calls is left out.
        calls = [] if t.is_gone else [str(call) for call in t.calls if not str(call).startswith("the JVM")]
        if calls:
            lines += [f'"{t.name}"', *(f"    at {call}" for call in calls)]
    return "\n".join(lines)


class Interrupted(Exception):
    """This program received a signal."""


class Signals:
    """Signals that this program receives. Each interrupts what is running with `Interrupted` and waits here."""

    def __init__(self) -> None:
        self.waiting: list[int] = []
        for name in ("SIGINT", "SIGTERM", "SIGHUP", "SIGQUIT"):
            if hasattr(signal, name):
                signal.signal(getattr(signal, name), self.receive)

    def receive(self, number: int, _: object) -> None:
        self.waiting.append(number)
        raise Interrupted()

    def pass_on(self, machine: Machine) -> None:
        while self.waiting:
            number = self.waiting.pop(0)
            if number == getattr(signal, "SIGQUIT", None):
                print(f"The threads:\n{thread_dump(machine)}", flush=True)
            else:
                # The JVM is told, and goes on with its shutdown hooks if it has some.
                machine.world.step(f"signal {machine.number}/0/{number}")


class Console:
    """Prints what an isolated program wrote since the last time."""

    def __init__(self, machine: Machine):
        self.machine, self.printed = machine, 0

    def show(self) -> None:
        text = self.machine.console
        print(text[self.printed:], end="", flush=True)
        self.printed = len(text)


def run(world: World, machine: Machine, max_steps: Optional[int], uses_host: bool) -> int:
    """Runs the program until it ends or can't go on, and returns the status to exit with. On this computer the program's
    output appears without us, and it waits forever if nothing is happening, like `java`: a signal can still arrive."""
    signals = Signals() if uses_host else None
    console = None if uses_host else Console(machine)
    longest = KEPT_SLICE if uses_host and world.history else SLICE
    steps = 0
    while True:
        try:
            if signals:
                signals.pass_on(machine)
            ended = world.run(max_steps=min(longest, max_steps - steps) if max_steps else longest)
            steps += ended.steps
            if console:
                console.show()
            status = machine.processes[0].status
            if status is not None:
                return status
            if ended.reason == "idle" and not signals:
                print(f"determino: after {steps} steps, no more steps possible and the program has not ended\n{thread_dump(machine)}",
                      file=sys.stderr)
                return STUCK
            if max_steps and steps >= max_steps:
                print(f"determino: did not finish after {steps} steps", file=sys.stderr)
                return STUCK
            if ended.reason == "idle":
                signal.pause()
        except Interrupted:
            pass
        except NativeMemoryError as e:
            print(f"determino: {e}", file=sys.stderr)
            return 1
        except NotModelled as e:
            if console:
                console.show()
            print(f"determino: not modelled: {e}", file=sys.stderr)
            return NOT_MODELLED


def isolated(world: World, command: Command, a: argparse.Namespace) -> Machine:
    return world.java(command.files, command.main_class, memory=a.memory, jdk=a.jdk, jvm=a.jvm, seed=a.seed,
                      options=command.options, arguments=command.arguments, pace=10)


def on_host(world: World, command: Command, a: argparse.Namespace) -> Machine:
    # As `java` has it: no class path that nobody named beside a module.
    if command.modules is not None or command.is_module:
        command.options.insert(0, f"--module-path={command.modules or ''}")
    if command.is_module and not command.has_path:
        command.path = ""
    return world.java(command.main if command.is_jar else command.path, command.main_class, os="host-passthrough",
                      memory=a.memory, jdk=a.jdk, jvm=a.jvm, seed=a.seed, options=command.options, arguments=command.arguments)


def main(args: Optional[list[str]] = None) -> int:
    p = argparse.ArgumentParser(prog="determino-java", usage="determino-java [OF DETERMINO...] [OF JAVA...] MAIN | -jar JAR [ARGUMENT...]",
                                description="Run a Java program like `java`: with the host's files, network, clock, and terminal, or in an isolated world.", allow_abbrev=False)
    p.add_argument("--isolated", action="store_true", help="run in an isolated, deterministic world; the next two options apply only in this mode")
    p.add_argument("--input", metavar="FILE", help="file to feed as standard input to the console")
    p.add_argument("--file", action="append", default=[], metavar="FILE", help="copy FILE into the isolated disk under the same name")
    p.add_argument("--save", metavar="FILE", help="save the entire run to FILE for `python3 -m determino --load FILE` (even on failure)")
    add_machine_options(p)
    chooses = p.add_mutually_exclusive_group()
    chooses.add_argument("--policy", metavar="TEXT", help="what a run does where nothing else decides, such as `--policy \"quantum=50 network=delayed\"`: a thread switch every 50 steps, and late network data")
    chooses.add_argument("--chaos", type=int, metavar="SEED", help="run with legal but unusual thread order, delays, and short reads and writes")
    p.add_argument("--max-steps", type=int, help="maximum number of steps to run before stopping; by default there is no limit")
    words = sys.argv[1:] if args is None else args
    # Each of ours but two has a word after it. From the first other on they are those of `java`, which begin with a hyphen, too.
    ours = 0
    while ours < len(words) and words[ours].split("=")[0] in p._option_string_actions:
        ours += 1 if "=" in words[ours] or words[ours] in ("-h", "--help", "--isolated") else 2
    a = p.parse_args(words[:ours])
    uses_host = not (a.isolated or a.input or a.file)
    print_any_letter()
    try:
        command = Command(words[ours:])
        if a.save and not uses_host and any(pathlib.Path(p).resolve() in pathlib.Path(a.save).resolve().parents for p in command.files.split(os.pathsep)):
            raise ValueError(f"--save {a.save}: target path is on the class path and would be read by the next run")
        world = World()
        world.policy = a.policy or "" if a.chaos is None else f"chaos={a.chaos}"
        uses_host |= command.only_tells
        machine = (on_host if uses_host else isolated)(world, command, a)
        for name in a.file + ([command.source] if command.source and not uses_host else []):
            with open(name, "rb") as f:
                machine.write_file(name.replace(os.sep, "/"), f.read())
        if a.input:
            with open(a.input, encoding="utf-8") as typed:
                machine.send_input(typed.read())
    except (ValueError, OSError) as e:
        print(f"determino-java: {e}", file=sys.stderr)
        return 2
    world.history = bool(a.save)
    status = run(world, machine, a.max_steps, uses_host)
    if a.save:
        world.save(a.save)
    return status


if __name__ == "__main__":
    sys.exit(main())
