"""A session of the debugger as a test, in Python or in Java.

The debugger notes how each command is said with the library (`Did`), next to the lines that the world's history has of it. Where
going back has cut a command short, or nothing says it, the lines themselves are written: a run of so many steps, or a step."""

from __future__ import annotations

import json
import keyword
import os
import re
from typing import Any, Iterable, Mapping, NamedTuple, Optional, Union

from ._points import Point
from ._thread import is_pattern

Who = tuple[int, int, int]


class NotWritable(ValueError):
    """The library has no words for something that was done."""


class Made(NamedTuple):
    """What a session began with: a program, a saved world, or the setup of one."""
    files: str
    main: str = ""
    options: Mapping[str, Any] = {}
    is_saved: bool = False
    is_setup: bool = False


class Until(NamedTuple):
    """A thread alone, to a point."""
    who: Who
    points: tuple[Point, ...]


class Steps(NamedTuple):
    who: Who
    times: int


class NextLine(NamedTuple):
    who: Who
    #: "over" calls, "into" them, or "out" of the one that it is in.
    how: str
    #: Alone, or with all but these.
    hold: Optional[tuple[Union[Who, str], ...]]
    #: Where it came to.
    to: Optional[Point]


def is_chaos(policy: str) -> bool:
    """Whether it is that and nothing more."""
    return re.fullmatch(r"chaos=\d+", policy) is not None


class Go(NamedTuple):
    points: tuple[Point, ...]
    hold: tuple[Union[Who, str], ...]
    #: As text; empty: the default.
    policy: str
    #: The thread that came to a point.
    found: Optional[Who]


class On(NamedTuple):
    """A method of a machine, a process or a thread. In Java, where it has a line in the history, that is written."""
    what: Union[Who, int, tuple[int, int]]
    method: str
    arguments: tuple[Any, ...] = ()
    named: tuple[tuple[str, Any], ...] = ()


How = Union[Until, Steps, NextLine, Go, On]


class Did(NamedTuple):
    lines: list[str]
    #: None: the lines say it.
    how: Optional[list[How]]
    #: The names that threads had then, if no other in their process had the same.
    names: dict[Who, str]
    #: Where the thread stood after it.
    note: str = ""
    #: The threads that there were before it, if that is known.
    there: Optional[frozenset[Who]] = None


class Asked(NamedTuple):
    """What was printed at the end: a static field, or a thread's local, and its value."""
    who: Who
    call: int
    text: str
    is_static: bool
    value: Any


def test_of(path: str, made: Made, did: Iterable[Did], asked: Iterable[Asked], ends: Iterable[tuple[str, Any]]) -> str:
    """The source of a test for a file of this name."""
    stem, kind = os.path.splitext(os.path.basename(path))
    if kind not in (".py", ".java") or not stem.isidentifier():
        raise ValueError("specify a file such as test_till.py or TillTest.java")
    writer: Writer = Python(made) if kind == ".py" else Java(made)
    for d in did:
        writer.does(d)
    for a in asked:
        writer.claims(a)
    if not asked:
        for what, value in ends:
            writer.ends(what, value)
    return writer.source(stem)


class Writer:
    """What the two languages have in common."""

    def __init__(self, made: Made):
        self.made = made
        self.body: list[str] = []
        self.variables: dict[Who, str] = {}
        self.names: dict[Who, str] = {}
        self.there: Optional[frozenset[Who]] = None
        #: A thread that the last run found, and no name for it yet: the line, to be changed if it is needed.
        self.found: Optional[tuple[int, Who]] = None

    def does(self, d: Did) -> None:
        self.names, self.there = {**self.names, **d.names}, d.there
        if d.how is not None:
            try:
                written = len(self.body), dict(self.variables), self.found
                for h in d.how:
                    self.do(h)
                return
            except NotWritable:
                n, self.variables, self.found = written
                del self.body[n:]
        for line in d.lines:
            self.repeat(line)
        if d.note:
            self.comment(f"now {d.note}")

    def do(self, h: How) -> None:
        raise NotImplementedError

    def repeat(self, line: str) -> None:
        """A line of the history."""
        words = line.split()
        if line == "changed":
            raise ValueError("cannot export as test: history contains unsupported modifications such as `set`")
        if words[0] == "run":
            return self.run_again(words[1], words[2:])
        m = re.fullmatch(r"(\d+)/(\d+)/(\d+)", line)
        if m:
            return self.do(Steps((int(m[1]), int(m[2]), int(m[3])), 1))
        self.step(line)

    def run_again(self, most: str, words: list[str]) -> None:
        hold: list[Union[Who, str]] = []
        only: list[Who] = []
        policy: list[str] = []
        rest = iter(words)
        kind = ""
        for w in rest:
            if "=" in w:
                policy.append(w)
            elif "/" in w:
                m, p, t = map(int, w.split("/"))
                (hold if kind == "hold" else only).append((m, p, t))
            elif w == "time" and next(rest) == "0":
                hold.append("time")
            elif w in ("no-disk", "no-arrivals"):
                hold.append("disk" if w == "no-disk" else "network")
            elif w in ("hold", "only"):
                kind = w
            else:
                raise ValueError(f"cannot export as test: {' '.join(words)}")
        self.run(Go((), tuple(hold), " ".join(policy), None), int(most), only)

    def run(self, go: Go, most: Optional[int] = None, only: Iterable[Who] = ()) -> None:
        raise NotImplementedError

    def step(self, step: str) -> None:
        raise NotImplementedError

    def comment(self, text: str) -> None:
        raise NotImplementedError

    def claims(self, a: Asked) -> None:
        raise NotImplementedError

    def ends(self, what: str, value: Any) -> None:
        raise NotImplementedError

    def source(self, stem: str) -> str:
        raise NotImplementedError

    def says_who(self, who: Who, is_new: bool = False) -> str:
        """The variable for a thread, which is made if it isn't there yet."""
        if who not in self.variables:
            name = self.names.get(who)
            words = re.findall(r"[A-Za-z0-9]+", name or "")
            variable = self.variable(words) if words else f"thread{who[2]}"
            if not variable.isidentifier() or keyword.iskeyword(variable) or variable in RESERVED or not variable.isascii():
                variable = f"thread{who[2]}"
            taken = set(self.variables.values())
            n = 2
            base = variable
            while variable in taken:
                variable, n = f"{base}_{n}", n + 1
            if self.found and self.found[1] == who and not is_new:
                at = self.found[0]
                self.body[at] = self.names_found(variable, self.body[at])
            elif not is_new and self.there is not None and who not in self.there:
                # It is held before it begins: the session went back over that.
                self.body.append(self.not_yet(variable, who))
            elif not is_new:
                self.body.append(self.finds(variable, who, name))
            self.variables[who] = variable
        return self.variables[who]

    def variable(self, words: list[str]) -> str:
        raise NotImplementedError

    def finds(self, variable: str, who: Who, name: Optional[str]) -> str:
        raise NotImplementedError

    def not_yet(self, variable: str, who: Who) -> str:
        """The same for one that will begin."""
        raise NotImplementedError

    def names_found(self, variable: str, run: str) -> str:
        """A run that ends as a thread comes to a point, and which that is."""
        raise NotImplementedError


#: Names that the tests use themselves, or that Java keeps.
RESERVED = {"world", "jvm", "determino", "abstract", "boolean", "byte", "case", "catch", "char", "const", "default", "do", "double",
            "enum", "extends", "final", "float", "goto", "implements", "int", "interface", "long", "native", "new", "package",
            "private", "protected", "public", "short", "static", "super", "switch", "this", "throw", "throws", "transient",
            "void", "volatile", "instanceof", "null", "true", "false", "print", "next"}


class Python(Writer):
    def variable(self, words: list[str]) -> str:
        return "_".join(words).lower()

    def finds(self, variable: str, who: Who, name: Optional[str]) -> str:
        if who == (0, 0, 0):
            return f"{variable} = jvm.main"
        if name is not None and who[:2] == (0, 0):
            return f"{variable} = jvm.thread({python_value(name)})"
        return f"{variable} = next(t for t in world.threads if t.who == {who})"

    def not_yet(self, variable: str, who: Who) -> str:
        return f"{variable} = determino.Thread(world, {who})"

    def names_found(self, variable: str, run: str) -> str:
        return f"{variable} = {run}.thread"

    def held(self, hold: Iterable[Union[Who, str]]) -> str:
        return ", ".join(python_value(h) if isinstance(h, str) else self.says_who(h) for h in hold)

    def do(self, h: How) -> None:
        if isinstance(h, Until):
            self.body.append(f"{self.says_who(h.who)}.until({', '.join(map(python_point, h.points))})")
        elif isinstance(h, Steps):
            self.body.append(f"{self.says_who(h.who)}.step({h.times if h.times > 1 else ''})")
        elif isinstance(h, NextLine):
            words = ["into=True"] if h.how == "into" else []
            method = "step_out" if h.how == "out" else "next_line"
            if h.hold is not None:
                words += ["all=True", *([f"hold=[{self.held(h.hold)}]"] if h.hold else [])]
            self.body.append(f"{self.says_who(h.who)}.{method}({', '.join(words)})")
        elif isinstance(h, Go):
            self.run(h)
        else:
            what = "jvm" if h.what in (0, (0, 0)) else \
                self.says_who(h.what) if isinstance(h.what, tuple) and len(h.what) == 3 else \
                f"world.machines[{h.what}]" if isinstance(h.what, int) else \
                f"world.machines[{h.what[0]}].processes[{h.what[1]}]"
            arguments = ", ".join(f"world.machines[{a.number}]" if isinstance(a, OtherMachine) else python_value(a) for a in h.arguments)
            arguments += "".join(f", {n}={python_value(a)}" for n, a in h.named) if arguments else ", ".join(f"{n}={python_value(a)}" for n, a in h.named)
            self.body.append(f"{what}.{h.method}({arguments})" if h.method not in ("disconnect", "reconnect", "set_latency", "set_bandwidth") else
                             f"world.{h.method}({what}, {arguments})")

    def run(self, go: Go, most: Optional[int] = None, only: Iterable[Who] = ()) -> None:
        words = []
        hold = self.held(go.hold)
        name = go.points[0].words[1] if go.points else ""
        if len(go.points) == 1 and go.points[0].words[0] == "begins" and name and not go.policy and go.found is not None \
                and go.found[:2] == (0, 0) and self.names.get(go.found) == name and go.found not in self.variables:
            line = f"{self.says_who(go.found, is_new=True)} = jvm.begin({', '.join([python_value(name), *([f'hold=[{hold}]'] if hold else [])])})"
            self.body.append(line)
            return
        if go.points:
            points = [python_point(p) for p in go.points]
            words.append(f"until={points[0]}" if len(points) == 1 else f"until=[{', '.join(points)}]")
        if hold:
            words.append(f"hold=[{hold}]")
        if alone := ", ".join(self.says_who(who) for who in only):
            words.append(f"only=[{alone}]")
        if is_chaos(go.policy):
            words.append(go.policy)
        elif go.policy:
            words.append(f"policy={python_value(go.policy)}")
        if most is not None:
            words.append(f"max_steps={most}")
        self.body.append(f"world.run({', '.join(words)})")
        self.found = None if go.found is None else (len(self.body) - 1, go.found)

    def step(self, step: str) -> None:
        self.body.append(f"world.step({python_value(step)})")

    def comment(self, text: str) -> None:
        self.body.append(f"# {one_line(text)}")

    def claims(self, a: Asked) -> None:
        if a.is_static and a.who[:2] == (0, 0):
            what = f"jvm.static_field({python_value(a.text)})"
        else:
            what = f"{self.says_who(a.who)}.calls[{a.call}].raw_locals[{python_value(a.text)}]"
        is_word = a.value is None or isinstance(a.value, bool)
        self.body.append(f"assert {what} {'is' if is_word else '=='} {python_value(a.value)}")

    def ends(self, what: str, value: Any) -> None:
        self.body.append(f"assert jvm.{what} == {python_value(value)}")

    def source(self, stem: str) -> str:
        m = self.made
        if m.is_saved:
            made = [f"world = determino.World.load({python_value(m.files)})", "jvm = world.machines[0]"]
        else:
            options = "".join(f", {k}={python_value(v)}" for k, v in m.options.items())
            made = ["world = determino.World()", f"jvm = world.java({python_value(m.files)}, {python_value(m.main)}{options})"]
            if m.is_setup:
                made = [f"world = determino.World.from_file({python_value(m.files)}{options})", "jvm = world.machines[0]"]
        name = stem if stem.startswith("test_") else f"test_{stem}"
        body = "".join(f"    {line}\n" for line in [*made, *self.body])
        return f"import determino\n\n\ndef {name}():\n{body}"


class Java(Writer):
    def __init__(self, made: Made):
        super().__init__(made)
        self.asserts: set[str] = set()

    def variable(self, words: list[str]) -> str:
        first, *others = words
        return first[0].lower() + first[1:] + "".join(w[0].upper() + w[1:] for w in others)

    def finds(self, variable: str, who: Who, name: Optional[str]) -> str:
        if who == (0, 0, 0):
            return f"EmulatedThread {variable} = jvm.main();"
        if name is not None and who[:2] == (0, 0):
            return f"EmulatedThread {variable} = jvm.thread({quoted(name)});"
        which = quoted("/".join(map(str, who)))
        return f"EmulatedThread {variable} = world.threads().stream().filter(t -> t.id().equals({which})).findFirst().orElseThrow();"

    def not_yet(self, variable: str, who: Who) -> str:
        raise ValueError(f"cannot export to Java: thread {'/'.join(map(str, who))} is held before starting; `free` it or export to Python")

    def names_found(self, variable: str, run: str) -> str:
        return f"EmulatedThread {variable} = {run.removesuffix(';')}.thread().orElseThrow();"

    def do(self, h: How) -> None:
        if isinstance(h, Until):
            self.body.append(f"{self.says_who(h.who)}.until({', '.join(map(java_point, h.points))});")
        elif isinstance(h, Steps):
            who = self.says_who(h.who)
            self.body.append(f"{who}.step();" if h.times == 1 else f"for (int i = 0; i < {h.times}; i++) {who}.step();")
        elif isinstance(h, NextLine):
            if h.hold is not None or h.to is None:
                raise NotWritable()
            self.body.append(f"{self.says_who(h.who)}.until({java_point(h.to)});")
        elif isinstance(h, Go):
            self.run(h)
        elif h.method == "send_input" and h.what == 0:
            self.body.append(f"jvm.sendInput({java_value(h.arguments[0])});")
        elif h.method == "fail":
            assert isinstance(h.what, tuple) and len(h.what) == 3
            self.body.append(f"{self.says_who(h.what)}.fail({', '.join(map(java_value, h.arguments))});")
        elif h.method == "fail_power" and h.what == 0:
            self.body.append("jvm.failPower();")
        else:
            raise NotWritable()

    def run(self, go: Go, most: Optional[int] = None, only: Iterable[Who] = ()) -> None:
        threads = [self.says_who(h) for h in go.hold if not isinstance(h, str)]
        words = [f".hold({', '.join(threads)})"] if threads else []
        words += [f".hold({java_value(h)})" if is_pattern(h) else f".hold{h.capitalize()}()"
                  for h in go.hold if isinstance(h, str)]
        if alone := ", ".join(self.says_who(who) for who in only):
            words.append(f".only({alone})")
        if is_chaos(go.policy):
            words.append(f".chaos({java_value(int(go.policy[6:]))})")
        elif go.policy:
            words.append(f".policy(Policy.parse({java_value(go.policy)}))")
        if most is not None:
            words.append(f".maxSteps({java_value(most)})")
        if go.points:
            if not words and len(go.points) == 1 and go.points[0].words[0] == "begins" and go.points[0].words[1] and go.found \
                    and go.found[:2] == (0, 0) and self.names.get(go.found) == go.points[0].words[1] and go.found not in self.variables:
                name = quoted(go.points[0].words[1])
                self.body.append(f"EmulatedThread {self.says_who(go.found, is_new=True)} = jvm.begin({name});")
                return
            words.append(f".until({', '.join(map(java_point, go.points))})")
        self.body.append(f"world.run(){''.join(words)}.go();")
        self.found = None if go.found is None else (len(self.body) - 1, go.found)

    def step(self, step: str) -> None:
        self.body.append(f"world.step({quoted(step)});")

    def comment(self, text: str) -> None:
        self.body.append(f"// {one_line(text)}")

    def equals(self, value: Any, what: str) -> None:
        if value is None:
            self.asserts.add("assertNull")
            self.body.append(f"assertNull({what});")
        else:
            self.asserts.add("assertEquals")
            self.body.append(f"assertEquals({java_value(value)}, {what});")

    def claims(self, a: Asked) -> None:
        if a.is_static and a.who[:2] == (0, 0):
            self.equals(a.value, f"jvm.staticField({quoted(a.text)})")
        else:
            self.equals(a.value, f"{self.says_who(a.who)}.calls().get({a.call}).rawLocals().get({quoted(a.text)})")

    def ends(self, what: str, value: Any) -> None:
        if what == "console":
            self.equals(value, "jvm.console()")
        else:
            self.asserts.add("assertEquals")
            self.body.append(f"assertEquals({value}, jvm.status().getAsInt());")

    def source(self, stem: str) -> str:
        m = self.made
        if m.is_setup:
            raise ValueError("a session from a world file can be exported as a Python test only")
        if m.is_saved:
            world = f"World.load(Path.of({quoted(m.files)}))"
            made = ["Machine jvm = world.machines().get(0);"]
        else:
            world = "new World()"
            options = "".join(java_setting(k, v) for k, v in m.options.items())
            made = [f"Machine jvm = world.java({quoted(m.files)}, {quoted(m.main)}){options}.start();"]
        asserts = "".join(f"import static org.junit.jupiter.api.Assertions.{a};\n" for a in sorted(self.asserts))
        body = "".join(f"            {line}\n" for line in [*made, *self.body])
        return (f"{asserts}{chr(10) if asserts else ''}import nz.rd.determino.world.*;\n"
                f"{'import java.nio.file.Path;' + chr(10) if m.is_saved else ''}import org.junit.jupiter.api.Test;\n\n"
                f"class {stem} {{\n    @Test\n    void theSameRunAgain() {{\n        try (World world = {world}) {{\n{body}"
                f"        }}\n    }}\n}}\n")


class OtherMachine(NamedTuple):
    number: int


def one_line(text: str) -> str:
    return text.encode("unicode_escape").decode()


def quoted(text: str) -> str:
    """In both languages, and with plain letters only."""
    return re.sub(r"\\u00([01][0-9a-f]|7f)", lambda m: f"\\{int(m[1], 16):03o}", json.dumps(text))


def python_value(value: Any) -> str:
    if isinstance(value, str):
        return quoted(value) if value.isascii() else repr(value)
    if isinstance(value, float) and (value != value or value in (float("inf"), float("-inf"))):
        return f"float({str(value)!r})"
    return repr(value)


def java_value(value: Any) -> str:
    if isinstance(value, bool):
        return str(value).lower()
    if isinstance(value, int):
        return "Long.MIN_VALUE" if value == -1 << 63 else f"{value}L"
    if isinstance(value, float):
        if value != value:
            return "Double.NaN"
        return f"Double.{'POSI' if value > 0 else 'NEGA'}TIVE_INFINITY" if abs(value) == float("inf") else repr(value)
    return quoted(value)


def java_setting(name: str, value: Any) -> str:
    """An option of `world.java` in Python as a method of `Machine.Settings`."""
    if name in ("arguments", "options"):
        return f".{name}({', '.join(map(quoted, value))})"
    if name == "quirks":
        return "".join(f".quirk({quoted(k)}, {java_value(v)})" for k, v in value.items())
    if name == "environment":
        return "".join(f".environment({quoted(k)}, {quoted(v)})" for k, v in value.items())
    names = {"class_path": "classPath", "gc": "autoCollect", "working_directory": "workingDirectory"}
    # These take an int.
    said = str(value) if name in ("bits", "processors", "stack", "user") else java_value(value)
    return f".{names.get(name, name)}({said})"


def python_point(p: Point) -> str:
    """As a string where there is one for it."""
    kind, *words = p.words
    if kind == "method" and "." in words[0] and " " not in words[0]:
        return python_value(words[0])
    if kind in ("line", "instruction"):
        return python_value(f"{words[0]}{':' if kind == 'line' else '@'}{words[1]}")
    if kind == "place" and words[1]:
        return python_value(f"{words[1]} {words[0]}")
    if kind == "new":
        return python_value(f"new {words[0]}")
    if kind == "says" and not words[0]:
        return f"determino.outputs({python_value(words[1])})"
    if kind == "ends":
        return "determino.ENDS"
    if kind in ("method", "place", "text", "begins"):
        return f"determino.{kind}({', '.join(python_value(w) for w in words if w)})"
    raise NotWritable()


def java_point(p: Point) -> str:
    kind, *words = p.words
    if kind in ("line", "instruction"):
        return f"Point.{kind}({quoted(words[0])}, {words[1]})"
    if kind == "place" and words[1] in ("load", "store"):
        return f"Point.{words[1]}({quoted(words[0])})"
    if kind == "says" and words[0]:
        raise NotWritable()
    names = {"method": "method", "place": "place", "new": "creates", "text": "text", "begins": "begins", "says": "outputs", "ends": "ends"}
    if kind not in names:
        raise NotWritable()
    return f"Point.{names[kind]}({', '.join(quoted(w) for w in words if w)})"
