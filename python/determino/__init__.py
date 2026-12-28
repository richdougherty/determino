"""determino's emulated world, from Python.

    import determino

    world = determino.World()
    jvm = world.java("classes", "Main")          # a machine; its JVM has started, and stands before the class Main
    a = jvm.begin("a")                           # goes on until a thread of that name begins
    a.until("Cache.put:42")                      # alone until it is about to do the first instruction of that line
    world.run(hold=[a])                          # all others go on until nothing can happen
    print(a.calls[0], jvm.static("Main.cache").size)
    world.run()                                  # and a goes on too, to the end
    print(jvm.console)

Nothing happens by itself. A world is plain data: `world.copy()` is another that goes its own way, and `world.step(...)`
does any one thing that `world.can()` names. The same calls give the same run each time.
"""

from __future__ import annotations

import contextlib
import errno
import os
import re
from typing import Any, Callable, Iterable, Iterator, Mapping, NamedTuple, Optional, Union

from . import _kept
from ._determino import CHOICES, COMPONENTS, NotModelled
from ._determino import Profile as _Profile
from ._determino import World as _World
from ._kept import kept

__all__ = [
    "Array", "CHOICES", "Call", "Compiled", "Ended", "File", "Machine", "NotModelled", "NotReached", "Object", "Played", "Point",
    "Process", "Profile", "Steps", "Thread", "View", "Views", "World",
    "begins", "instruction", "kept", "line", "method", "new", "place", "says", "text",
]


class NotReached(Exception):
    """A run ended before it came to the place that was asked for."""


class Point:
    """A place where a thread stops, before it does what is there."""

    def __init__(self, *words: object):
        self.words = [str(w) for w in words]

    def __repr__(self) -> str:
        return f"{self.words[0]}({', '.join(map(repr, self.words[1:]))})"

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Point) and self.words == other.words

    def __hash__(self) -> int:
        return hash(tuple(self.words))


def method(name: str) -> Point:
    """The first instruction of `Class.method`; of one of several with a descriptor, `Class.method(I)V`. If that has no code, as in
    an interface, the first instruction of whatever implements it.

    Classes are named with their package or without."""
    return Point("method", name)


def line(where: str, number: int) -> Point:
    """The first instruction of a source line, in `Class` or `Class.method`."""
    return Point("line", where, number)


def instruction(where: str, at: int) -> Point:
    """The instruction of `Class.method` that is `at` bytes into it, as `javap -c` and `Call.bytecode` number them."""
    return Point("instruction", where, at)


def place(name: str, kind: str = "") -> Point:
    """A step on `Class.field` of any object, on an element of an array, `int[]`, or on `Class` itself as a lock. The kind: load, store, swap, lock, try lock,
    unlock, wait, notify, and the others that `Thread.stands` shows. None: any."""
    return Point("place", name, kind)


def text(words: str) -> Point:
    """A step whose description, as `Thread.stands` gives it, has these words."""
    return Point("text", words)


def new(name: str) -> Point:
    """The making of an object of this class, or of an array, `new("Node[]")`. `Thread.fail` lets that fail."""
    return Point("new", name)


def begins(name: str = "") -> Point:
    """The very beginning of a thread of this name, or of any."""
    return Point("begins", name)


def says(words: str) -> Point:
    """A machine has just written these words to its console, on this run. Of one machine: `machine.says(words)`."""
    return Point("says", "", words)


#: A thread is gone: `world.run(until={thread: ENDS}, hold=...)`; of any thread, one that ends on this run.
ENDS = Point("ends")


def _next(calls: list[Call], into: bool) -> Point:
    return Point("into" if into else "next", len(calls), calls[0].line or 0)


_LINE = re.compile(r"([\w.$/<>]+):(\d+)")
_INSTRUCTION = re.compile(r"([\w.$/<>]+(?:\(.*)?)@(\d+)")
_KINDS = ("load", "store", "swap", "lock", "try lock", "unlock", "wait", "woken", "again", "try again", "notify")


def _point(p: Union[Point, str]) -> Point:
    """`Class.method`, `Class.method:12`, `Class:12`, `Class.method@16`, a step: `store Class.field`, `new Class`,
    `begins NAME`, `ends` or `says WORDS`."""
    if isinstance(p, Point):
        return p
    if p == "ends":
        return ENDS
    if p == "begins" or p.startswith("begins "):
        return begins(p[7:])
    if p.startswith("says "):
        return says(p[5:])
    if m := _LINE.fullmatch(p):
        return line(m[1], int(m[2]))
    if m := _INSTRUCTION.fullmatch(p):
        return instruction(m[1], int(m[2]))
    if p.startswith("new "):
        return new(p[4:])
    for kind in sorted(_KINDS, key=len, reverse=True):
        if p.startswith(kind + " "):
            return place(p[len(kind) + 1:], kind)
    if " " in p or "." not in p:
        raise ValueError(f"{p!r}: a method, a line or a step? See determino.method, line, place, text")
    return method(p)


def _points(until: object) -> list[Point]:
    if until is None:
        return []
    if isinstance(until, (Point, str)):
        return [_point(until)]
    return [_point(p) for p in until]


def _points_of(until: object) -> list[tuple[list[tuple[int, int, int]], Point]]:
    """Each with the threads that it is for: none are all."""
    if isinstance(until, dict):
        return [([t.who], p) for t, ps in until.items() for p in _points(ps)]
    return [([], p) for p in _points(until)]


class Ended:
    """How a run ended. `at` is the thread that stands at a point, and `point` which one. Without: nothing can happen but
    perhaps what was held (`rests`), or so many steps were done as were allowed (`limit`)."""

    def __init__(self, why: str, at: Optional[Thread], point: Optional[Point], steps: int):
        self.why, self.at, self.point, self.steps = why, at, point, steps

    def __bool__(self) -> bool:
        return self.at is not None

    def __repr__(self) -> str:
        where = f"{self.at} at {self.point}" if self.at else self.why
        return f"<{where} after {self.steps} steps>"


#: What can stand still in a run: a thread, or "disk", "network", "time".
Hold = Union["Thread", str]


def _given(value: object) -> tuple[str, object]:
    """A value as the world takes it: its kind, and itself."""
    if value is None:
        return "reference", 0
    if isinstance(value, Object):
        return "reference", value._at
    for kind, of in (("truth", bool), ("whole", int), ("float", float), ("text", str)):
        if isinstance(value, of):
            return kind, value
    raise TypeError(f"no value of Java's: {value!r}")


class Call:
    """One call that a thread is in."""

    def __init__(self, process: Process, told: tuple, who: tuple[int, int, int], number: int):
        self._process, self._who, self._number = process, who, number
        names, self._names, self._values, self.loader, self.source = told
        (self.class_name, self.method, self.descriptor, self.line, self.bytecode, self.instruction, self.locals,
         self.operands) = names

    @property
    def names_and_slots(self) -> list[tuple[str, int]]:
        return self._names

    @property
    def names(self) -> dict[str, int]:
        """The locals by their names, where the class file has them (javac -g). A reference is a number here:
        `thread.process.object(number)` is what is there."""
        return {name: self.locals[slot] for name, slot in self._names}

    @property
    def values(self) -> dict[str, object]:
        """The same with each local as what it is: an object, a string, a number, a truth."""
        return {name: self._process._value(v) for (name, _), v in zip(self._names, self._values)}

    def change(self, name: str, value: object) -> None:
        """Gives a local another value: a number, a truth, a string, an object or None. No step of the program does it."""
        self._process._world._w.change_local(self._who, self._number, name, *_given(value))

    def object(self, local: Union[int, str]) -> object:
        """What a local refers to, by its number or its name. In an instance method local 0 is `this`."""
        return self._process.object(self.names[local] if isinstance(local, str) else self.locals[local])

    def __repr__(self) -> str:
        # What the JVM does without a class file has only a name.
        name = f"{self.class_name}.{self.method}" if self.class_name else self.method
        return f"{name}:{self.line}" if self.line else name


class Object:
    """An object as memory has it now. Its fields are attributes, or `object["name"]` where a name is one of Python's."""

    def __init__(self, process: Process, at: int):
        self._process, self._at = process, at
        self._told

    @property
    def _told(self) -> tuple:
        found = self._process._world._w.thing(self._process._of, self._at)
        if found is None:
            raise ValueError(f"there is no object at {self._at}")
        return found

    @property
    def _class(self) -> str:
        return self._told[1]

    def _fields(self) -> dict[str, object]:
        """Those of the classes above come first; of two with one name the last counts."""
        kind, _, all_of = self._told
        return {name: self._process._value(v) for name, v in all_of} if kind == "object" else {}

    def __getitem__(self, name: str) -> object:
        return self._fields()[name]

    def __getattr__(self, name: str) -> object:
        if name.startswith("__"):
            raise AttributeError(name)
        try:
            return self._fields()[name]
        except KeyError:
            raise AttributeError(f"{self._class} has no field {name}") from None

    def __dir__(self) -> list[str]:
        return list(self._fields())

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Object) and (self._at, self._process) == (other._at, other._process)

    def __hash__(self) -> int:
        return hash(self._at)

    def __repr__(self) -> str:
        return f"<{self._class}@{self._at}>"


class Array(Object):
    def __len__(self) -> int:
        return len(self._told[2])

    def __getitem__(self, i: Union[int, slice]) -> object:
        found = self._told[2][i]
        return [self._process._value(v) for v in found] if isinstance(i, slice) else self._process._value(found)

    def __iter__(self):
        return iter(self[:])


class View:
    """How one thread has a place in memory now.

    may_load: what its next load of it may give, the newest first. Nothing: it has to wait for its own stores.
    on_its_way: its own stores to it that no other thread can see yet, the oldest first. None: not known yet, as it depends on a load
        that isn't done."""

    def __init__(self, process: _Runs, who: tuple[int, int, int], may_load: list, on_its_way: list):
        self.thread = Thread(process._world, who)
        self.may_load = [process._value(v) for v in may_load]
        self.on_its_way = [None if v is None else process._value(v) for v in on_its_way]

    def __repr__(self) -> str:
        on = f", on its way {self.on_its_way}" if self.on_its_way else ""
        return f"<{self.thread.name}: may load {self.may_load}{on}>"


class Views:
    """A field or an element as memory has it, `in_memory`, and as each thread has it: `views["reader"].may_load`. A load is taken
    to be one of its kind, plain or volatile, by a thread that has long known where the object is."""

    def __init__(self, name: str, is_volatile: bool, in_memory: object, threads: list[View]):
        self.name, self.is_volatile, self.in_memory, self.threads = name, is_volatile, in_memory, threads

    def __getitem__(self, thread: Union[Thread, str]) -> View:
        for v in self.threads:
            if thread in (v.thread, v.thread.name):
                return v
        raise KeyError(thread)

    def __repr__(self) -> str:
        return f"<{self.name}: {self.in_memory!r}, {self.threads}>"


class Thread:
    """A thread of a machine's process. It is a name for one: it says how the thread is now."""

    def __init__(self, world: World, who: tuple[int, int, int]):
        self._world, self.who = world, tuple(who)

    @property
    def machine(self) -> Machine:
        return Machine(self._world, self.who[0])

    @property
    def process(self) -> Process:
        return _process(self._world, *self.who[:2])

    @property
    def name(self) -> Optional[str]:
        """Of the virtual thread, if it carries one."""
        return self._world._w.thread_name(self.who)

    @property
    def is_gone(self) -> bool:
        return self._world._w.is_gone(self.who)

    @property
    def can_go(self) -> bool:
        """It could do its next step now. False: it waits, or it is gone."""
        return self._world._w.can_go(self.who)

    @property
    def stands(self) -> str:
        """The step that it is about to do. What only concerns the thread itself is `own` and the next instruction."""
        step = self._world._w.describe(self._written()).split(" ", 1)[1]
        calls = self.calls if step.startswith("own ") else []
        return f"own {calls[0].instruction}" if calls else step

    @property
    def calls(self) -> list[Call]:
        """The calls that it is in, the innermost first."""
        return [Call(self.process, c, self.who, n) for n, c in enumerate(self._world._w.calls(self.who))]

    def is_in(self, method: str) -> bool:
        """Whether one of its calls is of this method: `thread.is_in("Main.run")`."""
        return self._world._w.is_in(self.who, method)

    def is_at(self, *points: Union[Point, str]) -> bool:
        return self._world._w.is_at(self.who, [_point(p).words for p in points]) is not None

    def step(self, times: int = 1) -> Thread:
        for _ in range(times):
            if not self.can_go:
                own = self._world._w.waiting(self.who)
                hint = "; it waits for its own stores: `until` or the machine's `settle()` has them reach memory" if own else ""
                raise NotReached(f"{self} can't go on: it stands before {self.stands}{hint}")
            self._world.step(self._written())
        return self

    def until(self, *points: Union[Point, str], again: bool = False, most: int = 10_000_000) -> Thread:
        """Alone until it stands at one of these; it may stand there already, unless `again`. What it waits for must have
        been done: other threads don't go on. Its stores reach memory only when it can't go on without. After `most` steps
        it isn't thought to come there."""
        if again:
            self.step()
        ended = self._world.run(until=points, only=[self], most=most)
        if not ended:
            raise NotReached(f"{self} didn't come to {' or '.join(map(str, points))}: it stands before {self.stands}")
        return self

    def next_line(self, into: bool = False, *, all: bool = False, hold: Iterable[Hold] = ()) -> Ended:
        """To the next line of its source, over the calls on the way or into them. Alone, or `all` go on beside it."""
        point = _next(self.calls, into)
        return self._world.run(until={self: point}, only=[] if all else [self], hold=hold)

    def back_a_line(self) -> Thread:
        """Back to where it began the line before, in the same call or in the one that called it. From within a line: to its
        beginning. Only with `world.history`."""
        return self._goes_back("line")

    def back_a_step(self) -> Thread:
        """Back to before its last step: an access to memory, a lock or the system. Only with `world.history`."""
        return self._goes_back("step")

    def _goes_back(self, by: str) -> Thread:
        self._world._has_history()
        if not self._world._w.goes_back(self.who, by):
            raise NotReached(f"{self}: there is no {by} before this since the history began")
        return self

    def alone(self) -> Thread:
        """Until it waits or is gone."""
        self._world.run(only=[self], hold=["time"])
        return self

    def put_off(self) -> Thread:
        """What it stands before, a load or a store, is done later than what comes after it. Of an ARM processor; if the
        processor may not do that here, NotReached. A compare-and-set behind it brings the store out, unless that is put off
        too."""
        later = f"later {self._written()}"
        if later not in self._world.can():
            raise NotReached(f"{self} can't put off {self.stands}")
        self._world.step(later)
        return self

    def older(self, back: int = 1) -> Thread:
        """It loads, and gets not the newest value but one so many before; if the processor can't give it here, NotReached."""
        machine, process, thread = self.who
        older = f"older {machine}/{process}/{thread}/{back}"
        if older not in self._world.can():
            raise NotReached(f"{self} can't get an older value of {self.stands}")
        self._world.step(older)
        return self

    def high_first(self) -> Thread:
        """Of the two halves of a plain long or double that it stands before on 32 bits, it loads or stores the high one; the
        next step is the other. If it stands before no such one, or one that can be put off (then that does it), NotReached."""
        high = f"high {self._written()}"
        if high not in self._world.can():
            raise NotReached(f"{self} doesn't stand before two halves, but before {self.stands}")
        self._world.step(high)
        return self.step()

    def partly(self, count: int) -> Thread:
        """On Linux: it does the next `count` bytes of the read or write of a file that it stands before, and stays in the
        middle of it, where others see what is written so far. If that can't be, NotReached: there are no more than so many
        bytes, or a file that gets longer would not end with a page."""
        if not self._world._w.step(f"partly {self._written()}/{count}"):
            raise NotReached(f"{self} can't do {count} bytes of {self.stands}")
        return self

    def compile_loop(self, number: Optional[int] = None, **ways: Way) -> Compiled:
        """Alone until the loop that it is in begins again; there HotSpot's C2 compiles the loop and what follows it, and the
        thread goes over to that code. For what can be given see `Machine.compile`."""
        at = self._world._w.until_a_loop(self.who)
        if at is None:
            raise NotReached(f"{self} left the method, or waits, before a loop of it began again: it stands before {self.stands}")
        compiled = self.process._compile(self.who[:2], *at, number, ways)
        self._world.step(f"over {self._written()}")
        return compiled

    def until_it_can_fail(self, what: str) -> Thread:
        """Alone until it stands before a call ("stack"), a new object ("heap") or the start of a thread ("start"); then
        `fail` lets that fail."""
        if not self._world._w.until_it_can_fail(self.who, what):
            raise NotReached(f"{self} came to no such place: it stands before {self.stands}")
        return self

    def fail(self) -> None:
        self._world.step(f"fail {self._written()}")

    @property
    def idle(self) -> list[Idle]:
        """The locals that hold an object and that nothing reads any more. In compiled code they don't hold it."""
        process = self.process
        return [Idle(frame, local, method, process.object(at)) for frame, local, method, at in self._world._w.idle(self.who)]

    def forget(self, idle: Idle) -> None:
        """Lets go of what such a local holds, as compiled code does: a collection can take it."""
        self._world.step(f"forget {self._written()}/{idle.frame}/{idle.local}")

    def _written(self) -> str:
        return "/".join(map(str, self.who))

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Thread) and (self.who, self._world) == (other.who, other._world)

    def __hash__(self) -> int:
        return hash(self.who)

    def __repr__(self) -> str:
        name = self.name
        return f"<thread {self._written()}{f' {name!r}' if name else ''}{', gone' if self.is_gone else ''}>"


class Idle:
    """A local that holds an object and that nothing reads any more. frame: counted from the outermost, 0."""

    def __init__(self, frame: int, local: int, method: str, object: object):
        self.frame, self.local, self.method, self.object = frame, local, method, object

    def __repr__(self) -> str:
        return f"<local {self.local} of {self.method} holds {self.object!r}>"


class Goes:
    """A reference that the next collection clears, or a finalizer that it has run; and the object."""

    def __init__(self, process: _Runs, object: tuple[int, int], reference: tuple[int, int]):
        self._object, self._reference = object[0], reference[0]
        self.object, self.reference = process.object(object[1]), process.object(reference[1])

    def __repr__(self) -> str:
        return f"<{self.object!r} of {self.reference!r}>"


#: Which way, counted from 0; or a function that says so of the text of what a choice is about.
Way = Union[int, Callable[[str], int]]


class Compiled:
    """What was compiled of a method: with which number, and what that chose: each about what, which way was taken, of how many,
    and where."""

    def __init__(self, at: int, number: int, gone: bool, choices: list[tuple[str, int, int, str]]):
        self.number, self.choices = number, choices

    def __repr__(self) -> str:
        taken = "".join(f"\n  {about} {taken} of {of}: {what}" for about, taken, of, what in self.choices)
        return f"<compiled with {self.number}>{taken}"


class _Runs:
    """What a machine's first process and any other have in common."""

    _world: World
    #: Machine and process.
    _of: tuple[int, int]

    def _has(self, thread: Thread) -> bool:
        return thread.who[:2] == self._of

    def _written(self) -> str:
        return "/".join(map(str, self._of))

    @property
    def main(self) -> Thread:
        return Thread(self._world, (*self._of, 0))

    @property
    def threads(self) -> list[Thread]:
        """Those that aren't gone."""
        return self._threads()

    def _threads(self) -> list[Thread]:
        return [t for t in self._world.threads if self._has(t)]

    def thread(self, name: str) -> Thread:
        """The thread of this name, of those that have begun and aren't gone. For one that is still to come see `begin`; of several
        of one name take yours from `threads`, which has the oldest first."""
        found = [t for t in self._threads() if t.name == name]
        if len(found) > 1:
            raise ValueError(f"there are {len(found)} threads {name!r} on {self}; `threads` has them, the oldest first")
        if found:
            return found[0]
        raise NotReached(f"there is no thread {name!r} on {self} now; `begin` goes on until one begins")

    def begin(self, name: str, hold: Iterable[Hold] = (), *, most: int = 100_000_000) -> Thread:
        """The thread of this name at its very beginning. If it isn't there yet, all go on until it begins, but for those that
        are held. For several see `begin_all`."""
        return self.begin_all(name, hold=hold, most=most)[0]

    def begin_all(self, *names: str, hold: Iterable[Hold] = (), most: int = 100_000_000) -> list[Thread]:
        """The threads of these names, each at its very beginning and held there until all have begun, in whatever order they
        do. After `most` steps without one that begins, none is thought to: a program with a large library may need more."""
        there = [t for t in reversed(self._threads()) if t.name in names]
        found = {t.name: t for t in there if t.is_at(begins())}
        gone_on = sorted({t.name for t in there} - set(found))
        while missing := [n for n in names if n not in found]:
            ended = self._world.run(until=[begins(n) for n in missing], hold=[*hold, *found.values()], most=most)
            if ended and not self._has(ended.at):
                # Another's thread of that name: it goes on.
                ended.at.step()
                continue
            if not ended:
                hint = f"; {', '.join(gone_on)} had begun before: `thread` gives it" if gone_on else ""
                others = [t.name for t in self._threads() if t.name and t.name not in names]
                hint += f"; there are {', '.join(others)}" if others else ""
                raise NotReached(f"no thread {' or '.join(missing)} began on {self}: {ended}{hint}")
            found[ended.at.name] = ended.at
        return [found[n] for n in names]

    @property
    def status(self) -> Optional[int]:
        """With what the process ended. None: it hasn't."""
        return self._world._w.status(self._of)

    def static(self, name: str) -> object:
        """The static field `Class.field`, as memory has it now."""
        found = self._world._w.static_field(self._of, name)
        if found is None:
            raise ValueError(f"no static field {name}, or its class isn't there yet")
        return self._value(found)

    def statics(self, name: str) -> dict[str, object]:
        """The static fields that a class declares, as memory has them now. None of them if the class isn't there yet."""
        return {field: self._value(v) for field, v in self._world._w.statics(self._of, name)}

    def views(self, of: Union[str, Object], part: Union[str, int, None] = None) -> Views:
        """How each thread has one place in memory: the static field `views("Class.field")`, the field `views(object, "name")`,
        or the element `views(array, 3)`."""
        if isinstance(of, Object):
            found = self._world._w.views(self._of, str(part), of._at)
        else:
            found = self._world._w.views(self._of, of)
        if found is None:
            raise ValueError(f"nothing is there: {of}{'' if part is None else f', {part}'}")
        name, volatile, in_memory, threads = found
        return Views(name, volatile, self._value(in_memory), [View(self, *t) for t in threads])

    def object(self, at: int) -> object:
        """What a reference leads to: None, a str for a String, an Array or an Object."""
        return self._value(("reference", at))

    def change(self, of: Union[str, Object], *rest: Any) -> None:
        """Gives a place in memory another value at once, for all threads: `change("Class.field", 3)`, `change(object, "name", "x")`,
        `change(array, 3, None)`. A string becomes a new String. No step of the program does it, so what comes after is no longer
        what the program alone could do."""
        name, at, value = (of, 0, *rest) if isinstance(of, str) else (str(rest[0]), of._at, rest[1])
        self._world._w.change(self._of, name, at, *_given(value))

    def _value(self, told: tuple[str, object]) -> object:
        kind, v = told
        if kind != "reference":
            return v
        if v == 0:
            return None
        found = self._world._w.thing(self._of, v)
        if found is None:
            raise ValueError(f"there is no object at {v}")
        if found[0] == "text":
            return found[2]
        return (Array if found[0] == "array" else Object)(Process(self._world, *self._of), v)

    def compile(self, method: str, number: Optional[int] = None, **ways: Way) -> Compiled:
        """HotSpot's C2 compiles a method, as `Main.run`, or `Main.run(I)V` if there are several: calls from now on run that
        code, whose loads and stores may be fewer and in another order. As on a real JVM, what the method has never come to
        isn't compiled but left to the interpreter, so let it run once before.

        Much can be done one way or another. `ways` says how, by the names in `determino.CHOICES`: `branch=1` takes way 1 of
        every such choice; a function is given the text of what each choice is about and says which way. The others take
        way 0. What came of it tells all choices, and its number, which gives the same code again."""
        return self._compile(self._of, self._method(method)[0], 0, number, ways)

    def compile_quickly(self, method: str) -> None:
        """HotSpot's quick compiler C1 compiles a method: calls from now on run that code. It keeps the order of loads and
        stores and leaves nothing to choose. But a load can get what the thread itself has stored in that field before, even
        if a volatile load between the two shows that another thread has stored something newer (JDK-8391181)."""
        self._world.step(f"quick {self._written()}/{self._method(method)[0]}/0")

    def code(self, method: str) -> str:
        """The method's instructions, and those of all that was compiled of it, for a person."""
        return self._world._w.code(self._of, self._method(method)[0])

    def compiles(self, method: str, *about: str, most: int = 1000) -> list[int]:
        """The numbers of all different code that the method becomes if C2 may choose freely in these matters, and does the
        usual in others. `determino.CHOICES` has their names. An error if there are more than `most`."""
        for a in about:
            if a not in CHOICES:
                raise ValueError(f"{a!r} is none of {', '.join(CHOICES)}")
        return self._world._w.compiles(self._of, self._method(method)[0], 0, list(about), most)

    def discard(self, method: str) -> None:
        """The method's compiled code is thrown away; threads in it leave it at their next poll or return."""
        self._world.step(f"discard {self._written()}/{self._method(method)[0]}")

    @property
    def intrinsics(self) -> dict[str, str]:
        """The methods of the JDK's for which HotSpot has code of its own that is here too, by the names of HotSpot's options, and
        how each is done: "element", "word", "whole" or "off"; see `intrinsic`."""
        return dict(self._world._w.intrinsics(self._of))

    def intrinsic(self, name: str, on: bool = True, steps: str = "element") -> None:
        """From the next call on HotSpot's own code runs in the place of a method of the JDK's, or if off the JDK's Java code,
        which does the same in many more steps. All are on at first. `name` is one of `intrinsics`, a method as in
        `sun.security.provider.SHA2.implCompress0`, or `"all"`. `steps` says what of an array is taken in one step, for the sums
        of `java.util.zip`, `System.arraycopy` and zlib: `"element"`, `"word"`: as many bytes as HotSpot's code takes with one instruction and processors do
        at once, or `"whole"`: all of it, so that no other thread comes in between. With `"all"` only those change that have
        such steps: `intrinsic("all", steps="whole")` is for the start of a program with many libraries, and `steps="element"`
        for what is under test. To have one off from the start, give the machine HotSpot's
        option: `options=["-XX:-UseSHA256Intrinsics"]`."""
        self._world.step(f"intrinsic {self._written()}/{name}/{steps if on else 'off'}")

    def in_order(self, on: bool = True) -> None:
        """From now on each load and store happens at once and for all threads, as if there were one processor that does one thing
        after another; with False again as the processor of `memory=` does it. That is one of the orders that each processor
        allows, and the quickest to run: nothing waits, and nothing old can be seen. Both begin with all stores in memory,
        as after `settle`."""
        self._world.step(f"order {self._written()}/{'plain' if on else 'own'}")

    @contextlib.contextmanager
    def quick(self) -> Iterator[None]:
        """For a part of a run that isn't under test, such as a server's start:

            with jvm.quick():
                world.run(until="com.acme.Till.pay")

        Within it loads and stores happen `in_order`, and each intrinsic that can takes an array whole. Threads still take
        turns, and all that happens can happen on a real JVM. What is left out are orders that another run could have there.
        Afterwards everything is as it was before."""
        before = self.intrinsics
        was_in_order = self._world._w.in_order(self._of)
        self.in_order()
        self.intrinsic("all", steps="whole")
        try:
            yield
        finally:
            for name, steps in self.intrinsics.items():
                if steps != before[name]:
                    self.intrinsic(name, on=before[name] != "off", steps=before[name])
            self.in_order(was_in_order)

    def _method(self, name: str) -> tuple[int, str]:
        all = self._world._w.methods(self._of, name)
        if len(all) != 1:
            raise ValueError(f"there are {len(all)} methods {name}" + "".join(f"\n  {n}" for _, n in all))
        return all[0]

    def _compile(self, of: tuple[int, int], method: int, at: int, number: Optional[int], ways: dict[str, Way]) -> Compiled:
        for about in ways:
            if about not in CHOICES:
                raise ValueError(f"{about!r} is none of {', '.join(CHOICES)}")

        def way(about: str, of: int, what: str) -> int:
            chosen = ways.get(about, 0)
            return chosen(what) if callable(chosen) else chosen

        if number is None:
            number = self._world._w.number_for(of, method, at, way)
        elif ways:
            raise ValueError("a number says all ways")
        self._world.step(f"compile {of[0]}/{of[1]}/{method}/{at}/{number}")
        return [Compiled(*told) for told in self._world._w.compiled(of, method) if told[0] == at and told[1] == number][-1]

    def would_clear(self, soft: bool = False) -> list[Goes]:
        """What the next `collect` clears, in the order in which it tells of it."""
        return [Goes(self, *found) for found in self._world._w.would_go(self._of, soft)]

    def collect(self, soft: bool = False, *, keep: Iterable[Goes] = (), first: Iterable[Goes] = ()) -> None:
        """The garbage collector lets go of what nobody can reach. Of a machine with `gc=True`.

        A program hears of cleared references by a thread of the JDK's, so others have to go on for that: `world.run(...)`, not
        `thread.until(...)`, which has one thread go alone.

        keep: of `would_clear`, what this collection leaves, with all that it leads to. first: which references it tells of
        first, in this order."""
        for g in keep:
            self._world.step(f"keep {self._written()}/{g._object}")
        for g in first:
            self._world.step(f"first {self._written()}/{g._reference}")
        self._world.step(f"collect {self._written()}{'/soft' if soft else ''}")


class Process(_Runs):
    """A process of a machine. See `Machine.java` for more than the first."""

    def __init__(self, world: World, machine: int, number: int):
        self._world, self._of = world, (machine, number)

    @property
    def machine(self) -> Machine:
        return Machine(self._world, self._of[0])

    @property
    def number(self) -> int:
        """Counted from 0 on its machine. To programs it is one more: `ProcessHandle.pid()`."""
        return self._of[1]

    @property
    def output(self) -> str:
        """What it wrote to the console, where others may write, too."""
        return self._world._w.output(self._of)

    def kill(self) -> None:
        """It ends at once, and its program has no say in it: `kill -9`. What it had open is closed, its locks are let go, and
        what it stored in mapped files stays."""
        self._world.step(f"kill {self._written()}")

    def terminate(self) -> None:
        """It is asked to end: `kill` without more, or Ctrl-C at the console. A JVM runs its shutdown hooks, in threads of their
        own beside the others. Not on Windows."""
        self._world.step(f"signal {self._written()}/15")

    @property
    def command(self) -> list[str]:
        """The program that it was started as, and the words after it."""
        return self._world._w.command(self._of)

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Process) and self._of == other._of and self._world is other._world

    def __hash__(self) -> int:
        return hash(self._of)

    def __repr__(self) -> str:
        return f"<process {self._written()}>"


class Played(Process):
    """A process without a program: the script says what it does, one call of the kernel's at a time (`Machine.process`). Files,
    locks and the network treat it as any other process; only what it does next is the script's to say.

    What the kernel refuses is Python's `OSError`, as `FileNotFoundError`; the process goes on. If a call would have to wait, it
    is `NotReached`, and nothing has happened. With `now=False` the process stands before the call instead, does it when it can
    while the world goes on, and `answer` has what came of it."""

    def open(self, path: str, mode: str = "r", *, now: bool = True) -> File:
        """mode: r, w, a or x, and maybe a +, as Python's own `open` has them. Bytes, always."""
        return self._act(now, "open", path, mode)

    def file(self, number: int) -> File:
        """What it has open by this number. 0 is its input, 1 its output, 2 its errors: the console, or what the program chose
        that started it."""
        return File(self, number)

    def list(self, path: str, *, now: bool = True) -> list[str]:
        return self._act(now, "list", path)

    def make_directory(self, path: str, *, now: bool = True) -> None:
        self._act(now, "make directory", path)

    def remove(self, path: str, *, now: bool = True) -> None:
        self._act(now, "remove", path)

    def remove_directory(self, path: str, *, now: bool = True) -> None:
        self._act(now, "remove directory", path)

    def rename(self, path: str, to: str, *, now: bool = True) -> None:
        """What was there by the new name is replaced."""
        self._act(now, "rename", path, to)

    def connect(self, port: int, to: Optional[Machine] = None, *, now: bool = True) -> File:
        """With who listens there: on another machine, or on its own. Its request has to arrive there, which is a step of the
        network's, so this is mostly for `now=False`."""
        socket = self._act(True, "socket")
        address = self._world._w.address(to.number) if to else ""
        try:
            return self._act(now, "connect", socket.number, address, port)
        except (NotReached, OSError):
            socket.close()
            raise

    def listen(self, port: int) -> File:
        """Connections to this port are let in; `accept` gives them."""
        socket = self._act(True, "socket")
        try:
            self._act(True, "bind", socket.number, port)
            self._act(True, "listen", socket.number)
        except OSError:
            socket.close()
            raise
        return socket

    def print(self, words: str) -> None:
        """To the console."""
        self.file(1).write(words)

    def exit(self, status: int = 0, *, now: bool = True) -> None:
        self._act(now, "exit", status)

    def answer(self) -> object:
        """What came of its last call: what the method gives that began it, or its error. If it is still in it, `NotReached`."""
        came = self._world._w.answer(self._of)
        if came is None:
            raise NotReached(f"{self} has no answer yet: it stands before {self.main.stands}")
        return self._came(came)

    def _act(self, now: bool, call: str, *words: object) -> object:
        words = [str(w).lower() if isinstance(w, bool) else str(w) for w in words]
        if now:
            came = self._world._w.act(self._of, call, words)
            if came is None:
                raise NotReached(f"{self} would have to wait: {call}. With now=False it does")
            return self._came(came)
        self._world._w.leave(self._of, call, words)

    def _came(self, came: tuple[str, list[str]]) -> object:
        kind, words = came
        if kind == "error":
            number = getattr(errno, words[0], 0)
            raise OSError(number, os.strerror(number) if number else words[0])
        return {"nothing": lambda: None, "names": lambda: words, "number": lambda: int(words[0]),
                "truth": lambda: words[0] == "true", "open": lambda: File(self, int(words[0])),
                "bytes": lambda: words[0].encode("latin-1")}[kind]()

    def __repr__(self) -> str:
        return f"<played process {self._written()}>"


def _environment(all: Mapping[str, str]) -> list[str]:
    return [f"{name}={value}" for name, value in all.items()]


def _process(world: World, machine: int, number: int) -> Process:
    return (Played if world._w.is_played((machine, number)) else Process)(world, machine, number)


class File:
    """What a played process has open: a file, or a connection. Each call is as those of `Played`."""

    def __init__(self, process: Played, number: int):
        self._process, self.number = process, number

    def read(self, count: int = 1 << 20, at: Optional[int] = None, *, now: bool = True) -> bytes:
        """So many bytes at most, from where it is, or from a place. None at the end."""
        return self._act(now, "read", count, "" if at is None else at)

    def write(self, data: Union[bytes, str], at: Optional[int] = None, *, now: bool = True) -> int:
        """How many bytes it wrote. Text is UTF-8."""
        data = data.encode() if isinstance(data, str) else bytes(data)
        return self._act(now, "write", data.decode("latin-1"), "" if at is None else at)

    def seek(self, to: int, *, now: bool = True) -> int:
        return self._act(now, "seek", to)

    def size(self, *, now: bool = True) -> int:
        return self._act(now, "size")

    def truncate(self, size: int, *, now: bool = True) -> None:
        self._act(now, "resize", size)

    def sync(self, contents_only: bool = False, *, now: bool = True) -> None:
        """Until it is safe: `fsync`, or `fdatasync`."""
        self._act(now, "sync", contents_only)

    def lock(self, start: int = 0, count: int = (1 << 63) - 1, *, shared: bool = False, wait: bool = True,
             now: bool = True) -> bool:
        """The bytes are locked for the process, as Java's `FileLock` does it. If another has them, `wait=False` gives False."""
        return self._act(now, "lock", start, count, shared, wait)

    def unlock(self, start: int = 0, count: int = (1 << 63) - 1, *, now: bool = True) -> None:
        self._act(now, "unlock", start, count)

    def accept(self, *, now: bool = True) -> File:
        """The next connection that somebody has made with a port that it listens at."""
        return self._act(now, "accept")

    def shut_output(self, *, now: bool = True) -> None:
        """Nothing more comes from here; what the other end sends can still be read."""
        self._act(now, "says all")

    def close(self, *, now: bool = True) -> None:
        self._act(now, "close")

    def _act(self, now: bool, call: str, *words: object) -> object:
        return self._process._act(now, call, self.number, *words)

    def __eq__(self, other: object) -> bool:
        return isinstance(other, File) and (self._process, self.number) == (other._process, other.number)

    def __hash__(self) -> int:
        return hash(self.number)

    def __repr__(self) -> str:
        return f"<open {self.number} of {self._process!r}>"


class Machine(_Runs):
    """One machine of a world. What it says of threads, objects and code is about its first process, but for `threads`; see
    `processes` for others."""

    def __init__(self, world: World, number: int):
        self._world, self.number, self._of = world, number, (number, 0)

    @property
    def world(self) -> World:
        return self._world

    @property
    def threads(self) -> list[Thread]:
        """Those of all its processes that aren't gone."""
        return [t for t in self._world.threads if t.who[0] == self.number]

    @property
    def processes(self) -> list[Process]:
        """All since it was switched on, with those that have ended."""
        return [_process(self._world, self.number, p) for p in range(self._world._w.processes(self.number))]

    def process(self, name: str, *, arguments: Iterable[str] = ()) -> Played:
        """Another process, that the script plays: what it does is what `Played` is told. name, arguments: what others see of
        it, as `ProcessHandle.info()` gives them."""
        return Played(self._world, self.number, self._world._w.plays(self.number, name, list(arguments)))

    def program(self, path: str) -> None:
        """There is a program at this path, and the script plays it: if a program under test starts it, as by `ProcessBuilder`,
        the new process does nothing until it is told, and `processes` has it as a `Played` at the end."""
        self._world._w.program(self.number, path)

    def java(self, main: str = "", *, files: Optional[str] = None, class_path: Optional[str] = None,
             arguments: Iterable[str] = (), options: Iterable[str] = (), environment: Optional[Mapping[str, str]] = None,
             seed: Optional[int] = None, stack: int = 0, heap: int = 0, start: bool = True) -> Process:
        """Another process with a JVM, of the same JDK. It has the same disk, network, clocks and console as the others.

        files: a directory of more class files, or a jar, to put onto the disk; else it finds what is there.
        class_path: the first process's, if it isn't said.
        environment: the first process's, too.

        The others are as in `World.java`. If the power fails, only the first starts again."""
        _kept.reads(files)
        n = self._world._w.java_on(self.number, main, files, class_path, list(arguments), list(options),
                                  None if environment is None else _environment(environment), seed, stack, heap, start)
        return Process(self._world, self.number, n)

    @property
    def console(self) -> str:
        """What all its processes wrote to it."""
        return self._world._w.console(self.number)

    def says(self, words: str) -> Point:
        """For a run until this machine writes these words to its console."""
        return Point("says", self.number, words)

    def type(self, words: str) -> None:
        """Somebody types this at the console."""
        self._world._w.types(self.number, words)

    @property
    def files(self) -> list[str]:
        """The names on its disk but for the JDK's, as programs see them now."""
        return self._world._w.files(self.number)

    def file(self, path: str) -> Optional[bytes]:
        return self._world._w.file(self.number, path)

    def after_power_cuts(self, directory: str, most: int = 10_000) -> list[dict[str, Optional[bytes]]]:
        """What can be in the directory if the power fails now: one dict of paths and contents for each way in which the disk
        may have done what waits, or a part of it. A directory within has None. The first is that where it did nothing more.

        It looks at so many states of the disk at most; if that isn't enough, it is an error. `world.step` can do some of what waits before."""
        found = self._world._w.after_power_cuts(self.number, directory, most)
        if found is None:
            raise ValueError(f"the disk has more than {most} states that it can come to from here")
        return found

    def put(self, path: str, contents: Optional[bytes]) -> None:
        """A file that was there before anything ran; None makes a directory, as `after_power_cuts` tells of it."""
        self._world._w.put(self.number, path, contents)

    @property
    def quirks(self) -> dict[str, bool]:
        """The faults of real JVMs and systems that can be had here, and whether this machine has them. `World.java` can switch
        them."""
        return dict(self._world._w.quirks(self.number))

    def tick(self, seconds: float) -> None:
        """Time goes by, on this machine alone."""
        self._world.step(f"tick {self.number}/{round(seconds * 1e9)}")

    def shift_clock(self, seconds: float) -> None:
        """Somebody puts the wall clock forward by so much, or back."""
        self._world.step(f"set {self.number}/{round(seconds * 1e9)}")

    def fail_power(self, directory: Optional[str] = None, files: Optional[dict[str, Optional[bytes]]] = None) -> None:
        """The power fails and the machine starts again. With what its disk kept if it did nothing more; or, given one of
        `after_power_cuts(directory)`, with these files in the directory. Its clock goes on."""
        self._world.step(f"power {self.number}")
        if directory is not None:
            self._world._w.replace(self.number, directory, files or {})

    def has_room(self, pages: int | None) -> None:
        """Its disk is full but for so many pages of 4096 bytes. A write that finds room for a part of its bytes writes
        only these; the next one fails. None: there is always room again. Only on Linux."""
        self._world.step(f"room {self.number}/{-1 if pages is None else pages}")

    def settle(self) -> None:
        """All stores are in memory, and all threads have seen them."""
        self._world.step(f"settle {self.number}")

    def look(self, component: str) -> str:
        """The state of a component, as text for a person. `determino.COMPONENTS` has their names."""
        return self._world._w.look(component, self.number)

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Machine) and self.number == other.number and self._world is other._world

    def __hash__(self) -> int:
        return hash(self.number)

    def __repr__(self) -> str:
        return f"<machine {self.number}>"


class Steps(NamedTuple):
    """Steps of a thread that were of one kind and in the same calls, the outermost first."""
    thread: str
    kind: str
    calls: tuple[str, ...]
    steps: int


class Profile:
    """Where the steps of a program went: `World.profile` makes one. Printed, it is a table of the methods with the most
    steps. A step isn't a time: what takes many here can be quick on a real JVM, whose compiler leaves much of it out."""

    def __init__(self, every: int = 1009):
        self._p = _Profile(every)

    @property
    def all(self) -> list[Steps]:
        """All that was seen, the most steps first. The kinds: "own", "load", "store", "swap", "fence", "lock" and "system"."""
        return [Steps(thread, kind, tuple(calls), steps) for thread, kind, calls, steps in self._p.steps()]

    @property
    def steps(self) -> int:
        """How many there were, as far as those that were looked at tell."""
        return sum(s.steps for s in self.all)

    def by(self, what: str = "method") -> dict[str, int]:
        """The steps by one thing, the most first: "method", which is the innermost call; "within", each method with all that it
        called; "thread"; or "kind"."""
        ways: dict[str, Callable[[Steps], Iterable[str]]] = {
            "method": lambda s: s.calls[-1:], "within": lambda s: set(s.calls),
            "thread": lambda s: [s.thread], "kind": lambda s: [s.kind],
        }
        if what not in ways:
            raise ValueError(f"{what!r} is none of {', '.join(ways)}")
        of: dict[str, int] = {}
        for s in self.all:
            for name in ways[what](s):
                of[name] = of.get(name, 0) + s.steps
        return dict(sorted(of.items(), key=lambda i: (-i[1], i[0])))

    def save(self, path: str) -> None:
        """Into a file for programs that draw flame graphs: a line for each stack, `thread;outer;inner steps`."""
        of: dict[str, int] = {}
        for s in self.all:
            line = ";".join(name.replace(";", ",") for name in (s.thread, *s.calls))
            of[line] = of.get(line, 0) + s.steps
        with open(path, "w", encoding="utf-8") as f:
            f.writelines(f"{line} {steps}\n" for line, steps in sorted(of.items()))

    def __str__(self) -> str:
        all, own, within = self.steps, self.by("method"), self.by("within")
        if not all:
            return "no steps"

        def share(steps: int) -> str:
            return f"{100 * steps / all:5.1f}%"

        lines = [f"{all:,} steps: " + ", ".join(f"{share(n).strip()} {kind}" for kind, n in self.by("kind").items()),
                 "  itself  with calls  method"]
        lines += [f"  {share(n)}      {share(within[name])}  {name}" for name, n in list(own.items())[:25]]
        return "\n".join(lines)


class World:
    def __init__(self) -> None:
        self._w = _World()
        self._profile: Optional[Profile] = None

    @contextlib.contextmanager
    def profile(self, every: int = 1009) -> Iterator[Profile]:
        """Sees where the steps go that threads do in here, however they are run:

            with world.profile() as p:
                world.run()
            print(p)

        It looks at one of `every` steps. The run is the same as without, and the same run has the same profile. What
        `World.step` and `Thread.step` do isn't in it."""
        before, self._profile = self._profile, Profile(every)
        try:
            yield self._profile
        finally:
            self._profile = before

    def java(self, files: str, main: str = "", *, class_path: Optional[str] = None, memory: str = "plain",
             jdk: Optional[str] = None, name: Optional[str] = None, seed: Optional[int] = None, stack: int = 0,
             heap: int = 0, gc: Optional[bool] = None, disk: Optional[str] = None,
             pace: Optional[int] = None, options: Iterable[str] = (), arguments: Iterable[str] = (),
             environment: Mapping[str, str] = {},
             processors: Optional[int] = None, bits: Optional[int] = None, ipv6: bool = False,
             quirks: Mapping[str, bool] = {}, jvm: str = "hotspot", start: bool = True) -> Machine:
        """A machine that runs a Java program.

        files: a directory of class files, or a jar; or a class path of several, with `os.pathsep` between them.
        class_path: names within that directory, with commas between.
        memory: plain, x86, views, jam, arm, arm-8.0, arm-neoverse, armv7, power; and the last five with -interpreted or -mixed.
        jdk: the directory of a JDK, from 21 on; JAVA_HOME's if there is none. The machine has the system that this JDK is for:
        Linux, macOS or Windows 11.
        jvm: hotspot, or openj9 for OpenJ9's rules under the JDK's classes: who gets a monitor and a notice, how references come, and
        what the JVM says of itself and in its messages. With JDK 21 or 25 for Linux.
        options: of the `java` command, -Dname=value and those for modules. arguments: what `main` is given.
        processors: how many a program is told of; 4 if it isn't said.
        bits: 32 for a processor of 32 bits, x86 or ARM by the memory. So it is anyway with a JDK for one, or on armv7. The JDK has to
        be one for Linux.
        ipv6: the machine has IPv6 too, with ::1 for itself, as most real ones have.
        environment: what `System.getenv` tells. Nothing, if it isn't said.
        quirks: faults of the JVM and the system by name, to switch on or off: {"c1-keeps-own-stores": False}. Those not said
        are as in the JDK's release. `machine.quirks` lists them.
        seed: of what differs from machine to machine and run to run, such as random numbers, identity hashes and the order of names
        in a directory. Without one, a world's second machine has 1 and so on, so that no two draw the same.
        pace: how many nanoseconds go by in each of its steps. 0 if it isn't said: time stands still while anything can go on, and a
        program that computes until so much time is over never ends.
        start: the JVM has started already, and what comes next is the main class. False: it hasn't begun.
        stack: how many calls deep a thread can go; 0: as many as its stack has room for on a real JVM that interprets, by
            `-Xss` in `options` or the usual size. heap: how many bytes of objects there can be; 0: `-Xmx` in `options`, or a quarter of the machine's 8 GB.
        gc: whether `collect` can be called.
        disk: ext4, btrfs or apfs, the rules of a file system for what outlasts a power failure. None: all is safe at once."""
        if seed is None and self._w.machines:
            seed = self._w.machines
        for of in (files, jdk or _kept.jdk_here()):
            _kept.reads(of)
        n = self._w.java(files, main, class_path, memory, jdk, name or f"m{self._w.machines}", seed, stack, heap, gc,
                         disk, pace, list(options), list(arguments), _environment(environment), processors, bits, ipv6, list(quirks.items()), start, jvm)
        return Machine(self, n)

    def real_java(self, class_path: str, main: str = "", *, memory: str = "plain", jdk: Optional[str] = None, jvm: str = "hotspot",
                  seed: Optional[int] = None, gc: Optional[bool] = None, pace: int = 100, options: Iterable[str] = (),
                  arguments: Iterable[str] = (), processors: Optional[int] = None) -> Machine:
        """A machine that runs a Java program in the real world, as `java` does: with the files, the network, the clock, the
        terminal and the environment of this computer, from the directory that this Python program is in. What it writes and
        sends is really written and sent, and processes that it starts are real ones. The JVM hasn't begun.

        Its threads can still be held, stopped at a point and looked at. But nothing outside can be taken back. With
        `world.history = True` before it runs, what comes from outside is written down. Then a `copy` of the world is a recording of it,
        as is one that was saved and loaded: it can go back, and on along what was done, and nothing in it touches the real world.
        There can be one such machine in a world, beside others of the usual kind. On Linux and macOS, with a JDK for this computer.

        class_path: as `java` takes it. Without `main` it is a jar with a main class of its own.
        pace: how many nanoseconds of processor time each step counts for, where the program asks for that; the clock is the real one.
        processors: this computer's if it isn't said. The others are as in `java`."""
        n = self._w.real_java(class_path, main, memory, jdk, jvm, seed, gc, pace, list(options), list(arguments), processors or os.cpu_count() or 1)
        return Machine(self, n)

    def machine(self, name: Optional[str] = None) -> Machine:
        """A machine with Linux on which nothing runs yet, for processes that the script plays (`Machine.process`)."""
        return Machine(self, self._w.machine(name or f"m{self._w.machines}"))

    def toy(self, program: str, *, memory: str = "plain", name: Optional[str] = None) -> Machine:
        """A machine that runs a program of the small assembler."""
        return Machine(self, self._w.toy(name or f"m{self._w.machines}", memory, program))

    @property
    def machines(self) -> list[Machine]:
        return [Machine(self, n) for n in range(self._w.machines)]

    @property
    def threads(self) -> list[Thread]:
        """Of all machines, those that aren't gone."""
        return [Thread(self, who) for who in self._w.threads() if not self._w.is_gone(who)]

    def run(self, until: object = None, *, hold: Iterable[Hold] = (), only: Iterable[Thread] = (),
            most: int = 100_000_000, seconds: Optional[float] = None, turn: int = 10_000) -> Ended:
        """Goes on in a plain order until a thread stands at one of the points, or nothing can happen.

        until: a point or several; or a dict from thread to its points.
        hold: what stands still. Threads, with the stores of theirs that aren't in memory yet; and any of these words:
        "disk", so that what programs don't sync stays unsafe (else the disks do what waits when nothing else can happen;
        Linux gets to it within half a minute); "network", so that what a socket sends stays on its way until
        `step("arrive ...")` (else it is at the other end at once); "time", so that no time goes by (else it does when
        nothing else can happen, for threads that are held, too).
        only: all threads but these stand still.
        most: so many steps at most, some half a minute: a thread can spin for what never comes.
        seconds: so much time goes by at most where nothing else can happen. Where threads only wait for later than that, the
        run `rests`: `seconds=1` for a program with a thread that looks round every minute and does nothing else.
        turn: so many steps a thread does at most before the next has its turn."""
        return self._runs(_points_of(until), hold, only, most=most, seconds=seconds, turn=turn)

    def _runs(self, points: list, hold: Iterable[Hold] = (), only: Iterable[Thread] = (), *, most: int,
              seconds: Optional[float] = None, turn: int = 10_000) -> Ended:
        hold = list(hold)
        still = {h for h in hold if isinstance(h, str)}
        if unknown := still - {"disk", "network", "time"}:
            raise ValueError(f"{', '.join(sorted(unknown))}: a thread, or \"disk\", \"network\" or \"time\"")
        told = [(who, p.words) for who, p in points]
        why, who, i, n = self._w.run([t.who for t in hold if not isinstance(t, str)], [t.who for t in only], told, turn, most,
                                       0.0 if "time" in still else seconds, "network" not in still, "disk" not in still, self._profile and self._profile._p)
        return Ended(why, Thread(self, who) if who is not None else None, points[i][1] if i is not None else None, n)

    @property
    def history(self) -> bool:
        """Whether what is done from now on is written down, so that one can go back over it. Off at first. What a script changes
        by other means than steps and runs can be gone back over, but not into.

        With a machine in the real world (`real_java`) what comes from there is written down, too. That world can't go back itself,
        but a copy of it can, while the real one goes on. In the copy `run` and `step` go along what was done, to its end, and
        threads go as they went."""
        return self._w.history

    @history.setter
    def history(self, on: bool) -> None:
        self._w.history = on

    def back_to(self, *points: object) -> Optional[Thread]:
        """Back to the last time before now that a thread stood at one of the points, as `run` takes them, and that thread:
        `world.back_to("store Box.ready")` is before the last write of it. None: there was none since the history began, and the
        world is as it was. It takes about as long as what was done since took."""
        return self._goes_to(points, False)

    def on_to(self, *points: object) -> Optional[Thread]:
        """On through what was gone back over, to the next time that a thread stands at one of the points. None: to its end. What is
        done in any other way takes the place of what was still to come."""
        return self._goes_to(points, True)

    def _goes_to(self, points: tuple, on: bool) -> Optional[Thread]:
        self._has_history()
        of = points[0] if len(points) == 1 else points
        found = self._w.goes_to([(who, p.words) for who, p in _points_of(of)], on)
        return found and Thread(self, found[0])

    def undo(self) -> bool:
        """Back to before the last run or change, or before some single steps on end. False: there is nothing."""
        self._has_history()
        return self._w.undo()

    def redo(self) -> bool:
        """On to after what was gone back over: a run, a change, or some steps. False: there is nothing."""
        self._has_history()
        return self._w.redo()

    def script(self) -> list[str]:
        """What was done since the history began, up to now, a line for each: a step in its own form, `run 1200 hold 0/0/2` for a run
        of so many steps, or `changed` for something else, as a file that was put onto a disk."""
        self._has_history()
        return self._w.script()

    def follow(self, script: Iterable[str]) -> None:
        """Does what the lines of a script say, on a world as the one that it began with. ValueError: a line can't be done here, and those
        before it have been."""
        self._w.follow(list(script))

    def _has_history(self) -> None:
        if not self._w.history:
            raise ValueError("nothing is written down: world.history = True before what is to be gone back over")

    def can(self) -> list[str]:
        """Each thing that can happen next, as `step` takes it."""
        return self._w.can()

    def step(self, step: str) -> None:
        if not self._w.step(step):
            raise ValueError(f"it can't happen now: {self._w.describe(step)}")

    def cut(self, a: Machine, b: Machine) -> None:
        """Nothing that either sends to the other arrives. For one way only: `step("cut 0/1")`, from machine 0 to 1."""
        self.step(f"cut {a.number}/{b.number}")
        self.step(f"cut {b.number}/{a.number}")

    def mend(self, a: Machine, b: Machine) -> None:
        self.step(f"mend {a.number}/{b.number}")
        self.step(f"mend {b.number}/{a.number}")

    def describe(self, step: str) -> str:
        return self._w.describe(step)

    @property
    def lossy(self) -> bool:
        """Whether a packet can be lost."""
        return self._w.lossy

    @lossy.setter
    def lossy(self, lossy: bool) -> None:
        self._w.lossy = lossy

    def copy(self) -> World:
        w = World()
        w._w = self._w.copy()
        return w

    def same_as(self, other: World) -> bool:
        """Whether all of the two is the same."""
        return self._w == other._w

    def save(self, path: str) -> None:
        """Into a file, which `World.load` reads back, with the same version of determino and the same JDK there. With
        `world.history` all that there is to go back over is in it too: whoever loads it goes on, or back, from the same place.
        `determino.kept` does it by itself, and knows when to make it anew."""
        self._w.save(path)

    @staticmethod
    def load(path: str) -> World:
        _kept.reads(path)
        w = World()
        w._w = _World.load(path)
        return w
