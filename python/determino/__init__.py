"""Python interface to determino's emulated world.

    import determino

    world = determino.World()
    jvm = world.java("classes", "Main")          # a machine; its JVM has started, and stands before the class Main
    a = jvm.begin("a")                           # goes on until a thread of that name begins
    a.until("Cache.put:42")                      # alone until it is about to do the first instruction of that line
    world.run(hold=[a])                          # all others go on until nothing can happen
    print(a.calls[0], jvm.static_field("Main.cache").size)
    world.run()                                  # and a goes on too, to the end
    print(jvm.console)

Nothing happens by itself. A world is plain data: `world.copy()` creates an independent copy, and `world.step(...)` runs
any single step named by `world.possible_steps()`. Identical calls give the same run each time."""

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
    "Array", "CHOICES", "Call", "Compiled", "Ended", "File", "Machine", "NotModelled", "NotReached", "Object", "ScriptedProcess", "Point",
    "Process", "Profile", "Steps", "Thread", "View", "Views", "World",
    "begins", "instruction", "kept", "line", "creates", "method", "place", "says", "text",
]


class NotReached(Exception):
    """A run ended before reaching the requested place."""


class Point:
    """A place where a thread stops before doing what is there."""

    def __init__(self, *words: object):
        self.words = [str(w) for w in words]

    def __repr__(self) -> str:
        return f"{self.words[0]}({', '.join(map(repr, self.words[1:]))})"

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Point) and self.words == other.words

    def __hash__(self) -> int:
        return hash(tuple(self.words))


def method(name: str) -> Point:
    """The first instruction of `Class.method`, or `Class.method(I)V` with a descriptor when there are overloads. If it has no
    code, as in an interface, the first instruction of whatever implements it.

    Classes can be named with or without their package."""
    return Point("method", name)


def line(where: str, number: int) -> Point:
    """The first instruction of a source line, in `Class` or `Class.method`."""
    return Point("line", where, number)


def instruction(where: str, at: int) -> Point:
    """The instruction of `Class.method` at byte offset `at`, as numbered by `javap -c` and `Call.bytecode`."""
    return Point("instruction", where, at)


def place(name: str, kind: str = "") -> Point:
    """A step on `Class.field` of any object, on an array element such as `int[]`, or on `Class` itself as a lock. The kind:
    load, store, swap, lock, try lock, unlock, wait, notify, or any other kind shown by `Thread.next_step`. Without one: any."""
    return Point("place", name, kind)


def text(words: str) -> Point:
    """A step whose description, as returned by `Thread.next_step`, contains these words."""
    return Point("text", words)


def creates(name: str) -> Point:
    """The allocation of an object of this class, or of an array such as `creates("Node[]")`. `Thread.fail` can make it fail."""
    return Point("new", name)


def begins(name: str = "") -> Point:
    """The very beginning of a thread with this name, or of any thread."""
    return Point("begins", name)


def says(words: str) -> Point:
    """A machine has just written these words to its console during this run. For one machine, use `machine.says(words)`."""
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
        return creates(p[4:])
    for kind in sorted(_KINDS, key=len, reverse=True):
        if p.startswith(kind + " "):
            return place(p[len(kind) + 1:], kind)
    if " " in p or "." not in p:
        raise ValueError(f"{p!r} is not a method, line, or step; see determino.method, line, place, text")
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
    """How a run ended. `thread` is the thread standing at a point, and `point` is that point. Without those, either nothing else
    can happen except perhaps what was held (`rests`), or the step limit was reached (`limit`)."""

    def __init__(self, reason: str, thread: Optional[Thread], point: Optional[Point], steps: int):
        self.reason, self.thread, self.point, self.steps = reason, thread, point, steps

    def __bool__(self) -> bool:
        return self.thread is not None

    def __repr__(self) -> str:
        where = f"{self.thread} at {self.point}" if self.thread else self.reason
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
    raise TypeError(f"not a Java value: {value!r}")


class Call:
    """One active call of a thread."""

    def __init__(self, process: Process, told: tuple, who: tuple[int, int, int], number: int):
        self._process, self._who, self._number = process, who, number
        names, self._names, self._values, self.loader, self.source = told
        (self.class_name, self.method, self.descriptor, self.line, self.bytecode, self.instruction, self.locals,
         self.operands) = names

    @property
    def names_and_slots(self) -> list[tuple[str, int]]:
        return self._names

    @property
    def raw_locals(self) -> dict[str, int]:
        """Local variables by name, where the class file includes them (javac -g). References are numbers here:
        `thread.process.object_at(number)` returns the referenced object."""
        return {name: self.locals[slot] for name, slot in self._names}

    @property
    def values(self) -> dict[str, object]:
        """Local variables by name, with each value resolved to an object, a string, a number, or a boolean."""
        return {name: self._process._value(v) for (name, _), v in zip(self._names, self._values)}

    def change(self, name: str, value: object) -> None:
        """Sets a local variable to another value: a number, a boolean, a string, an object, or None. No step of the program
        performs this change."""
        self._process._world._w.change_local(self._who, self._number, name, *_given(value))

    def local(self, local: Union[int, str]) -> object:
        """The object a local variable refers to, by its slot number or name. In an instance method, local 0 is `this`."""
        return self._process.object_at(self.raw_locals[local] if isinstance(local, str) else self.locals[local])

    def __repr__(self) -> str:
        # What the JVM does without a class file has only a name.
        name = f"{self.class_name}.{self.method}" if self.class_name else self.method
        return f"{name}:{self.line}" if self.line else name


class Object:
    """An object as memory currently holds it. Access its fields as attributes, or `object["name"]` when a name conflicts
    with Python's."""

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
        """Fields of superclasses come first; if two share a name, the last one takes precedence."""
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
    """How one thread currently sees a location in memory.

    may_load: values its next load may return, newest first. Nothing: it has to wait for its own stores.
    on_its_way: its own stores to this location that no other thread can see yet, oldest first. None: not known yet, as it
        depends on a load that is not done."""

    def __init__(self, process: _Runs, who: tuple[int, int, int], may_load: list, on_its_way: list):
        self.thread = Thread(process._world, who)
        self.may_load = [process._value(v) for v in may_load]
        self.on_its_way = [None if v is None else process._value(v) for v in on_its_way]

    def __repr__(self) -> str:
        on = f", on its way {self.on_its_way}" if self.on_its_way else ""
        return f"<{self.thread.name}: may load {self.may_load}{on}>"


class Views:
    """A field or array element as held in `in_memory`, and as seen by each thread: `views["reader"].may_load`. A load is
    taken to match the field's kind (plain or volatile) by a thread that has long known where the object is."""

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
    """A thread of a machine's process. It acts as a handle for the thread and reflects its current state."""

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
        """The name of the virtual thread that it carries, if any."""
        return self._world._w.thread_name(self.who)

    @property
    def is_gone(self) -> bool:
        return self._world._w.is_gone(self.who)

    @property
    def can_go(self) -> bool:
        """Whether the thread can perform its next step now. False if it is waiting or has finished."""
        return self._world._w.can_go(self.who)

    @property
    def next_step(self) -> str:
        """The step the thread is about to perform. Operations that concern only the thread itself are `own` and the next
        instruction."""
        step = self._world._w.describe(self._written()).split(" ", 1)[1]
        calls = self.calls if step.startswith("own ") else []
        return f"own {calls[0].instruction}" if calls else step

    @property
    def calls(self) -> list[Call]:
        """The thread's active calls, innermost first."""
        return [Call(self.process, c, self.who, n) for n, c in enumerate(self._world._w.calls(self.who))]

    def is_in(self, method: str) -> bool:
        """Whether any of the thread's active calls is in this method: `thread.is_in("Main.run")`."""
        return self._world._w.is_in(self.who, method)

    def is_at(self, *points: Union[Point, str]) -> bool:
        return self._world._w.is_at(self.who, [_point(p).words for p in points]) is not None

    def step(self, times: int = 1) -> Thread:
        for _ in range(times):
            if not self.can_go:
                own = self._world._w.waiting(self.who)
                hint = "; it is waiting for its own stores to reach memory (use `until` or the machine's `settle()`)" if own else ""
                raise NotReached(f"{self} cannot continue: next step is {self.next_step}{hint}")
            self._world.step(self._written())
        return self

    def until(self, *points: Union[Point, str], again: bool = False, max_steps: int = 10_000_000) -> Thread:
        """Runs this thread alone until it stands at one of these points; it may already stand there unless `again` is true.
        Anything it waits for must already be done, because other threads do not run. Its stores reach memory only when it
        cannot proceed without them. After `max_steps` steps, it is assumed not to get there."""
        if again:
            self.step()
        ended = self._world.run(until=points, only=[self], max_steps=max_steps)
        if not ended:
            raise NotReached(f"{self} did not reach {' or '.join(map(str, points))}: next step is {self.next_step}")
        return self

    def next_line(self, into: bool = False, *, all: bool = False, hold: Iterable[Hold] = ()) -> Ended:
        """Runs to the next line of source, stepping over or into calls along the way. Runs this thread alone, or with `all`
        threads alongside it."""
        point = _next(self.calls, into)
        return self._world.run(until={self: point}, only=[] if all else [self], hold=hold)

    def back_a_line(self) -> Thread:
        """Steps back to the beginning of the previous source line, in the same call or its caller. From within a line, steps back
        to its beginning. Only with `world.history`."""
        return self._goes_back("line")

    def back_a_step(self) -> Thread:
        """Steps back to before the thread's last step: a memory access, a lock, or a system operation. Only with `world.history`."""
        return self._goes_back("step")

    def _goes_back(self, by: str) -> Thread:
        self._world._has_history()
        if not self._world._w.goes_back(self.who, by):
            raise NotReached(f"{self}: no earlier {by} in history")
        return self

    def alone(self) -> Thread:
        """Runs this thread alone until it waits or finishes."""
        self._world.run(only=[self], hold=["time"])
        return self

    def put_off(self) -> Thread:
        """Defers the load or store the thread stands before so it happens after what follows it. Applies to an ARM processor; if
        the processor cannot reorder it here, NotReached. A compare-and-set after it forces the store out, unless that is put
        off too."""
        later = f"later {self._written()}"
        if later not in self._world.possible_steps():
            raise NotReached(f"{self} cannot defer {self.next_step}")
        self._world.step(later)
        return self

    def load_older(self, back: int = 1) -> Thread:
        """Performs a load that returns a value from a given number of writes earlier rather than the newest value; if the processor
        cannot provide it here, NotReached."""
        machine, process, thread = self.who
        older = f"older {machine}/{process}/{thread}/{back}"
        if older not in self._world.possible_steps():
            raise NotReached(f"{self} cannot get an older value of {self.next_step}")
        self._world.step(older)
        return self

    def high_first(self) -> Thread:
        """On a 32-bit processor, loads or stores the high half first of the plain long or double access the thread stands
        before; the next step accesses the other half. If the thread does not stand before such an access, or stands before
        one that can be put off (which handles it), NotReached."""
        high = f"high {self._written()}"
        if high not in self._world.possible_steps():
            raise NotReached(f"{self} is not at two halves; next step is {self.next_step}")
        self._world.step(high)
        return self.step()

    def partly(self, count: int) -> Thread:
        """On Linux, performs the next `count` bytes of the file read or write the thread stands before and pauses in the middle,
        so others see what has been written so far. If that cannot happen, NotReached: there are no more than `count` bytes, or
        an extending file would not end on a page boundary."""
        if not self._world._w.step(f"partly {self._written()}/{count}"):
            raise NotReached(f"{self} cannot perform {count} bytes of {self.next_step}")
        return self

    def compile_loop(self, number: Optional[int] = None, **ways: Way) -> Compiled:
        """Runs this thread alone until the loop it is in begins again; HotSpot's C2 then compiles the loop and what follows it,
        and the thread switches to that code. See `Machine.compile` for accepted arguments."""
        at = self._world._w.until_a_loop(self.who)
        if at is None:
            raise NotReached(f"{self} left the method, or is waiting, before the loop began again: next step is {self.next_step}")
        compiled = self.process._compile(self.who[:2], *at, number, ways)
        self._world.step(f"over {self._written()}")
        return compiled

    def until_it_can_fail(self, what: str) -> Thread:
        """Runs this thread alone until it stands before a call ("stack"), a new object ("heap"), or the start of a thread
        ("start"); `fail` can then make that operation fail."""
        if not self._world._w.until_it_can_fail(self.who, what):
            raise NotReached(f"{self} did not reach such a place: next step is {self.next_step}")
        return self

    def fail(self) -> None:
        self._world.step(f"fail {self._written()}")

    @property
    def idle_locals(self) -> list[IdleLocal]:
        """Local variables that hold an object and are no longer read. In compiled code, they do not hold the object."""
        process = self.process
        return [IdleLocal(frame, local, method, process.object_at(at)) for frame, local, method, at in self._world._w.idle(self.who)]

    def forget(self, idle: IdleLocal) -> None:
        """Releases the object held by such a local variable, as compiled code does, so garbage collection can collect it."""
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


class IdleLocal:
    """A local variable that holds an object and is no longer read.

    frame: counted from the outermost, 0."""

    def __init__(self, frame: int, local: int, method: str, object: object):
        self.frame, self.local, self.method, self.object = frame, local, method, object

    def __repr__(self) -> str:
        return f"<local {self.local} of {self.method} holds {self.object!r}>"


class Clearable:
    """A reference that the next garbage collection clears, or a finalizer that it has run, together with the object."""

    def __init__(self, process: _Runs, object: tuple[int, int], reference: tuple[int, int]):
        self._object, self._reference = object[0], reference[0]
        self.object, self.reference = process.object_at(object[1]), process.object_at(reference[1])

    def __repr__(self) -> str:
        return f"<{self.object!r} of {self.reference!r}>"


#: Which way, counted from 0; or a function that says so of the text of what a choice is about.
Way = Union[int, Callable[[str], int]]


class Compiled:
    """Details of a compiled method: its compilation number and the choices made (what each choice was about, which way was
    taken out of how many, and where)."""

    def __init__(self, at: int, number: int, gone: bool, choices: list[tuple[str, int, int, str]]):
        self.number, self.choices = number, choices

    def __repr__(self) -> str:
        taken = "".join(f"\n  {about} {taken} of {of}: {what}" for about, taken, of, what in self.choices)
        return f"<compiled with {self.number}>{taken}"


class _Runs:
    """Common interface shared by a machine's first process and additional processes."""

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
        """Threads that have not finished."""
        return self._threads()

    def _threads(self) -> list[Thread]:
        return [t for t in self._world.threads if self._has(t)]

    def thread(self, name: str) -> Thread:
        """The live thread with this name. For a thread that has not started yet, see `begin`; if several share a name, select
        from `threads`, which lists the oldest first."""
        found = [t for t in self._threads() if t.name == name]
        if len(found) > 1:
            raise ValueError(f"there are {len(found)} threads named {name!r} on {self}; `threads` contains them, oldest first")
        if found:
            return found[0]
        raise NotReached(f"there is no thread named {name!r} on {self} right now; use `begin` to advance until one starts")

    def begin(self, name: str, hold: Iterable[Hold] = (), *, max_steps: int = 100_000_000) -> Thread:
        """Returns the thread with this name at its very beginning. If it has not started yet, runs all non-held threads until it
        begins. For multiple threads, see `begin_all`."""
        return self.begin_all(name, hold=hold, max_steps=max_steps)[0]

    def begin_all(self, *names: str, hold: Iterable[Hold] = (), max_steps: int = 100_000_000) -> list[Thread]:
        """Returns the threads with these names, each held at its very beginning until all have begun, in whatever order they
        start. If `max_steps` steps pass without one starting, none is assumed to start; a program with a large library may need more."""
        there = [t for t in reversed(self._threads()) if t.name in names]
        found = {t.name: t for t in there if t.is_at(begins())}
        gone_on = sorted({t.name for t in there} - set(found))
        while missing := [n for n in names if n not in found]:
            ended = self._world.run(until=[begins(n) for n in missing], hold=[*hold, *found.values()], max_steps=max_steps)
            if ended and not self._has(ended.thread):
                # Another's thread of that name: it goes on.
                ended.thread.step()
                continue
            if not ended:
                hint = f"; {', '.join(gone_on)} started earlier: `thread` returns it" if gone_on else ""
                others = [t.name for t in self._threads() if t.name and t.name not in names]
                hint += f"; there are {', '.join(others)}" if others else ""
                raise NotReached(f"no thread {' or '.join(missing)} started on {self}: {ended}{hint}")
            found[ended.thread.name] = ended.thread
        return [found[n] for n in names]

    @property
    def status(self) -> Optional[int]:
        """The exit status of the process, or None if it has not ended."""
        return self._world._w.status(self._of)

    def static_field(self, name: str) -> object:
        """The current value of the static field `Class.field` in memory."""
        found = self._world._w.static_field(self._of, name)
        if found is None:
            raise ValueError(f"no static field {name}, or its class is not loaded yet")
        return self._value(found)

    def static_fields(self, name: str) -> dict[str, object]:
        """The static fields declared by a class as currently held in memory. None of them if the class is not loaded yet."""
        return {field: self._value(v) for field, v in self._world._w.statics(self._of, name)}

    def views(self, of: Union[str, Object], part: Union[str, int, None] = None) -> Views:
        """How each thread currently sees one memory location: the static field `views("Class.field")`, the field
        `views(object, "name")`, or the element `views(array, 3)`."""
        if isinstance(of, Object):
            found = self._world._w.views(self._of, str(part), of._at)
        else:
            found = self._world._w.views(self._of, of)
        if found is None:
            raise ValueError(f"no value for {of}{'' if part is None else f', {part}'}")
        name, volatile, in_memory, threads = found
        return Views(name, volatile, self._value(in_memory), [View(self, *t) for t in threads])

    def object_at(self, at: int) -> object:
        """What a reference points to: None, a str for a String, an Array, or an Object."""
        return self._value(("reference", at))

    def change(self, of: Union[str, Object], *rest: Any) -> None:
        """Immediately sets a memory location to another value for all threads: `change("Class.field", 3)`,
        `change(object, "name", "x")`, or `change(array, 3, None)`. A string creates a new String. No step of the program
        performs this change, so subsequent behaviour is no longer what the program alone could do."""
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
        """Compiles a method with HotSpot's C2, specified as `Main.run` or `Main.run(I)V` when overloaded. Subsequent calls run
        that code, whose loads and stores may be fewer and in another order. As on a real JVM, paths the method has never
        reached are left to the interpreter rather than compiled, so run it once beforehand.

        `ways` controls compilation choices by the names in `determino.CHOICES`: `branch=1` takes way 1 of every such choice,
        or pass a function that receives the description of each choice and returns which way to take. Other choices take way 0.
        The result reports all choices made and a compilation number that reproduces the same code."""
        return self._compile(self._of, self._method(method)[0], 0, number, ways)

    def compile_quickly(self, method: str) -> None:
        """Compiles a method with HotSpot's C1 quick compiler; subsequent calls run that code. It preserves the order of loads and
        stores and leaves no choices. However, a load can return a value the thread itself previously stored to that field,
        even if an intervening volatile load shows that another thread stored something newer (JDK-8391181)."""
        self._world.step(f"quick {self._written()}/{self._method(method)[0]}/0")

    def code(self, method: str) -> str:
        """Human-readable instructions for the method and all compiled versions of it."""
        return self._world._w.code(self._of, self._method(method)[0])

    def compile_variants(self, method: str, *about: str, max_variants: int = 1000) -> list[int]:
        """Compilation numbers of all distinct code variants C2 can produce when choosing freely in these matters and using
        defaults in others. `determino.CHOICES` has their names. An error if there are more than `max_variants`."""
        for a in about:
            if a not in CHOICES:
                raise ValueError(f"{a!r} is not one of {', '.join(CHOICES)}")
        return self._world._w.compiles(self._of, self._method(method)[0], 0, list(about), max_variants)

    def discard(self, method: str) -> None:
        """Discards the method's compiled code; threads running it leave it at their next poll or return."""
        self._world.step(f"discard {self._written()}/{self._method(method)[0]}")

    @property
    def intrinsics(self) -> dict[str, str]:
        """JDK methods that have HotSpot intrinsics modelled here, keyed by HotSpot option name, with how each is done:
        "element", "word", "whole", or "off"; see `intrinsic`."""
        return dict(self._world._w.intrinsics(self._of))

    def intrinsic(self, name: str, on: bool = True, steps: str = "element") -> None:
        """Configures whether subsequent calls to a JDK method run HotSpot's intrinsic or, when off, the JDK's Java code (which
        does the same work in many more steps). All intrinsics are enabled initially. `name` is a key from `intrinsics`, a
        method such as `sun.security.provider.SHA2.implCompress0`, or `"all"`. `steps` sets how much of an array is processed
        in one step for `java.util.zip` checksums, `System.arraycopy`, and zlib: `"element"`, `"word"` (as many bytes as
        HotSpot's instruction takes and processors do atomically), or `"whole"` (the entire array at once, with no other thread
        interleaving). With `"all"`, only intrinsics with step sizes change: `intrinsic("all", steps="whole")` suits program
        startup with many libraries, and `steps="element"` suits code under test. To disable an intrinsic from startup, give
        the machine HotSpot's option: `options=["-XX:-UseSHA256Intrinsics"]`."""
        self._world.step(f"intrinsic {self._written()}/{name}/{steps if on else 'off'}")

    def in_order(self, on: bool = True) -> None:
        """When enabled, each load and store takes effect immediately for all threads, as on a single processor executing
        operations sequentially; passing False restores the processor behaviour of `memory=`. Sequential execution is one of the
        orders every processor allows and the fastest to run: nothing waits and no stale values are visible. Both modes start
        by flushing all stores to memory, as after `settle`."""
        self._world.step(f"order {self._written()}/{'plain' if on else 'own'}")

    @contextlib.contextmanager
    def quick(self) -> Iterator[None]:
        """Context manager for parts of a run not under test, such as a server's start:

            with jvm.quick():
                world.run(until="com.acme.Till.pay")

        Within it, loads and stores execute `in_order`, and each intrinsic that can takes an array whole. Threads still take
        turns, and everything that happens can happen on a real JVM. What is omitted are orders that another run could take
        there. Everything is restored afterwards."""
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
            raise ValueError(f"there are {len(all)} methods matching {name}" + "".join(f"\n  {n}" for _, n in all))
        return all[0]

    def _compile(self, of: tuple[int, int], method: int, at: int, number: Optional[int], ways: dict[str, Way]) -> Compiled:
        for about in ways:
            if about not in CHOICES:
                raise ValueError(f"{about!r} is not one of {', '.join(CHOICES)}")

        def way(about: str, of: int, what: str) -> int:
            chosen = ways.get(about, 0)
            return chosen(what) if callable(chosen) else chosen

        if number is None:
            number = self._world._w.number_for(of, method, at, way)
        elif ways:
            raise ValueError("a number already sets every choice: leave out the named ones")
        self._world.step(f"compile {of[0]}/{of[1]}/{method}/{at}/{number}")
        return [Compiled(*told) for told in self._world._w.compiled(of, method) if told[0] == at and told[1] == number][-1]

    def would_clear(self, soft: bool = False) -> list[Clearable]:
        """What the next `collect` clears, in the order in which it reports them."""
        return [Clearable(self, *found) for found in self._world._w.would_go(self._of, soft)]

    def collect(self, soft: bool = False, *, keep: Iterable[Clearable] = (), first: Iterable[Clearable] = ()) -> None:
        """Runs the garbage collector to reclaim unreachable objects on a machine with `gc=True`.

        A JDK thread notifies the program of cleared references, so other threads must be allowed to run (`world.run(...)`, not
        `thread.until(...)`, which runs one thread alone).

        keep: entries from `would_clear` to retain in this collection, along with everything reachable from them.
        first: references to report first, in this order."""
        for g in keep:
            self._world.step(f"keep {self._written()}/{g._object}")
        for g in first:
            self._world.step(f"first {self._written()}/{g._reference}")
        self._world.step(f"collect {self._written()}{'/soft' if soft else ''}")


class Process(_Runs):
    """A process of a machine. See `Machine.java` to start additional processes."""

    def __init__(self, world: World, machine: int, number: int):
        self._world, self._of = world, (machine, number)

    @property
    def machine(self) -> Machine:
        return Machine(self._world, self._of[0])

    @property
    def number(self) -> int:
        """Process index on its machine, counted from 0. Programs see it as one higher: `ProcessHandle.pid()`."""
        return self._of[1]

    @property
    def output(self) -> str:
        """What this process wrote to the console (other processes may write there too)."""
        return self._world._w.output(self._of)

    def kill(self) -> None:
        """Terminates the process immediately without giving its program a say (`kill -9`). Open files are closed, its locks are
        released, and data stored in mapped files remains."""
        self._world.step(f"kill {self._written()}")

    def terminate(self) -> None:
        """Requests the process to end (`kill` without a signal, or Ctrl-C at the console). A JVM runs its shutdown hooks in
        separate threads alongside the others. Not supported on Windows."""
        self._world.step(f"signal {self._written()}/15")

    @property
    def command(self) -> list[str]:
        """The program command and arguments used to start the process."""
        return self._world._w.command(self._of)

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Process) and self._of == other._of and self._world is other._world

    def __hash__(self) -> int:
        return hash(self._of)

    def __repr__(self) -> str:
        return f"<process {self._written()}>"


class ScriptedProcess(Process):
    """A scripted process without a program: the script drives it one kernel call at a time (`Machine.scripted_process`). Files, locks,
    and the network treat it like any other process; only what it does next comes from the script.

    Kernel errors raise Python's `OSError` (such as `FileNotFoundError`), and the process continues. If a call would have
    to wait, it is `NotReached` and nothing happens. With `now=False`, the process stands before the call instead, completes
    it when it can while the world runs, and `answer` holds the result."""

    def open(self, path: str, mode: str = "r", *, now: bool = True) -> File:
        """Opens a file.

        mode: r, w, a, or x, optionally with +, as in Python's `open`. Always in bytes."""
        return self._act(now, "open", path, mode)

    def file(self, number: int) -> File:
        """The file that it has open by this number. 0 is standard input, 1 is standard output, and 2 is standard error: the
        console, or whatever the parent process chose."""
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
        """Renames a file, replacing whatever was at the new name."""
        self._act(now, "rename", path, to)

    def connect(self, port: int, to: Optional[Machine] = None, *, now: bool = True) -> File:
        """Connects to a listener on this machine or another machine. Its connection request must arrive as a network step, so
        this is mostly used with `now=False`."""
        socket = self._act(True, "socket")
        address = self._world._w.address(to.number) if to else ""
        try:
            return self._act(now, "connect", socket.number, address, port)
        except (NotReached, OSError):
            socket.close()
            raise

    def listen(self, port: int) -> File:
        """Listens for incoming connections on this port; `accept` returns them."""
        socket = self._act(True, "socket")
        try:
            self._act(True, "bind", socket.number, port)
            self._act(True, "listen", socket.number)
        except OSError:
            socket.close()
            raise
        return socket

    def print(self, words: str) -> None:
        """Writes to the console."""
        self.file(1).write(words)

    def exit(self, status: int = 0, *, now: bool = True) -> None:
        self._act(now, "exit", status)

    def answer(self) -> object:
        """The result of its last call: the return value of the method that began it, or its error. If still in
        progress, `NotReached`."""
        came = self._world._w.answer(self._of)
        if came is None:
            raise NotReached(f"{self} has no answer yet: next step is {self.main.next_step}")
        return self._came(came)

    def _act(self, now: bool, call: str, *words: object) -> object:
        words = [str(w).lower() if isinstance(w, bool) else str(w) for w in words]
        if now:
            came = self._world._w.act(self._of, call, words)
            if came is None:
                raise NotReached(f"{self} would have to wait: {call}; pass now=False to allow waiting")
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
        return f"<scripted process {self._written()}>"


def _environment(all: Mapping[str, str]) -> list[str]:
    return [f"{name}={value}" for name, value in all.items()]


def _process(world: World, machine: int, number: int) -> Process:
    return (ScriptedProcess if world._w.is_scripted((machine, number)) else Process)(world, machine, number)


class File:
    """An open file or connection held by a scripted process. Each call behaves like those of `ScriptedProcess`."""

    def __init__(self, process: ScriptedProcess, number: int):
        self._process, self.number = process, number

    def read(self, count: int = 1 << 20, at: Optional[int] = None, *, now: bool = True) -> bytes:
        """Reads at most the given number of bytes from the current position or a given offset. Returns no bytes at end of file."""
        return self._act(now, "read", count, "" if at is None else at)

    def write(self, data: Union[bytes, str], at: Optional[int] = None, *, now: bool = True) -> int:
        """Writes bytes or UTF-8 text and returns the number of bytes written."""
        data = data.encode() if isinstance(data, str) else bytes(data)
        return self._act(now, "write", data.decode("latin-1"), "" if at is None else at)

    def seek(self, to: int, *, now: bool = True) -> int:
        return self._act(now, "seek", to)

    def size(self, *, now: bool = True) -> int:
        return self._act(now, "size")

    def truncate(self, size: int, *, now: bool = True) -> None:
        self._act(now, "resize", size)

    def sync(self, contents_only: bool = False, *, now: bool = True) -> None:
        """Flushes buffered data until durable: `fsync` or `fdatasync`."""
        self._act(now, "sync", contents_only)

    def lock(self, start: int = 0, count: int = (1 << 63) - 1, *, shared: bool = False, wait: bool = True,
             now: bool = True) -> bool:
        """Locks the byte range for the process, matching Java's `FileLock`. If another process holds the lock, `wait=False`
        returns False."""
        return self._act(now, "lock", start, count, shared, wait)

    def unlock(self, start: int = 0, count: int = (1 << 63) - 1, *, now: bool = True) -> None:
        self._act(now, "unlock", start, count)

    def accept(self, *, now: bool = True) -> File:
        """Accepts the next incoming connection on a listening port."""
        return self._act(now, "accept")

    def shutdown_output(self, *, now: bool = True) -> None:
        """Closes the write half of the connection; data sent by the other end can still be read."""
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
    """One machine in a world. Methods for threads, objects, and code apply to its first process, except `threads`; see
    `processes` for other processes."""

    def __init__(self, world: World, number: int):
        self._world, self.number, self._of = world, number, (number, 0)

    @property
    def world(self) -> World:
        return self._world

    @property
    def threads(self) -> list[Thread]:
        """Live threads across all processes on this machine."""
        return [t for t in self._world.threads if t.who[0] == self.number]

    @property
    def processes(self) -> list[Process]:
        """All processes since boot, including those that have ended."""
        return [_process(self._world, self.number, p) for p in range(self._world._w.processes(self.number))]

    def scripted_process(self, name: str, *, arguments: Iterable[str] = ()) -> ScriptedProcess:
        """Adds a scripted process, which does what the methods of `ScriptedProcess` tell it.

        name, arguments: command name and arguments visible to others via `ProcessHandle.info()`."""
        return ScriptedProcess(self._world, self.number, self._world._w.add_scripted(self.number, name, list(arguments)))

    def register_program(self, path: str) -> None:
        """Registers a scripted program at this path. When a program under test starts it (such as via `ProcessBuilder`), the
        new process does nothing until driven by the script, and appears at the end of `processes` as a `ScriptedProcess`."""
        self._world._w.program(self.number, path)

    def java(self, main: str = "", *, files: Optional[str] = None, class_path: Optional[str] = None,
             arguments: Iterable[str] = (), options: Iterable[str] = (), environment: Optional[Mapping[str, str]] = None,
             seed: Optional[int] = None, stack: int = 0, heap: int = 0, start: bool = True) -> Process:
        """Starts another JVM process using the same JDK. It shares the machine's disk, network, clocks, and console.

        files: a directory of more class files or a jar to place on the disk; otherwise it uses what is already there.
        class_path: defaults to the first process's class path.
        environment: defaults to the first process's environment.

        Other parameters match `World.java`. On power failure, only the first process starts again."""
        _kept.reads(files)
        n = self._world._w.java_on(self.number, main, files, class_path, list(arguments), list(options),
                                  None if environment is None else _environment(environment), seed, stack, heap, start)
        return Process(self._world, self.number, n)

    @property
    def console(self) -> str:
        """What all processes on this machine wrote to the console."""
        return self._world._w.console(self.number)

    def says(self, words: str) -> Point:
        """A point, for a run until this machine writes these words to its console."""
        return Point("says", self.number, words)

    def type(self, words: str) -> None:
        """Sends typed input to the console."""
        self._world._w.types(self.number, words)

    @property
    def files(self) -> list[str]:
        """Current file paths on this machine's disk, excluding JDK files."""
        return self._world._w.files(self.number)

    def file(self, path: str) -> Optional[bytes]:
        return self._world._w.file(self.number, path)

    def after_power_cuts(self, directory: str, max_states: int = 10_000) -> list[dict[str, Optional[bytes]]]:
        """Possible directory states if power fails now: one dict of paths and contents for each way pending disk operations may
        have completed in full or in part. Subdirectories map to None. The first dict represents no further disk writes
        completing.

        Checks at most the given number of disk states; an error if that is not enough. `world.step` can complete some pending
        operations beforehand."""
        found = self._world._w.after_power_cuts(self.number, directory, max_states)
        if found is None:
            raise ValueError(f"more than {max_states} disk states are reachable from here")
        return found

    def put(self, path: str, contents: Optional[bytes]) -> None:
        """Places a file on disk before anything runs; passing None creates a directory, matching `after_power_cuts`."""
        self._world._w.put(self.number, path, contents)

    @property
    def quirks(self) -> dict[str, bool]:
        """Modelled faults of real JVMs and systems, and whether each is enabled on this machine. `World.java` can toggle them."""
        return dict(self._world._w.quirks(self.number))

    def tick(self, seconds: float) -> None:
        """Advances time on this machine alone."""
        self._world.step(f"tick {self.number}/{round(seconds * 1e9)}")

    def shift_clock(self, seconds: float) -> None:
        """Shifts the machine's wall clock forward or backward by the given amount."""
        self._world.step(f"set {self.number}/{round(seconds * 1e9)}")

    def fail_power(self, directory: Optional[str] = None, files: Optional[dict[str, Optional[bytes]]] = None) -> None:
        """Simulates a power failure and reboot. Starts with what the disk kept if no further writes completed, or with the files
        from a state returned by `after_power_cuts(directory)`. The clock continues advancing."""
        self._world.step(f"power {self.number}")
        if directory is not None:
            self._world._w.replace(self.number, directory, files or {})

    def limit_disk_space(self, pages: int | None) -> None:
        """Limits free disk space to the given number of 4096-byte pages. A write with room for part of its bytes writes only
        those, and the next write fails. Passing None removes the space limit. Linux only."""
        self._world.step(f"room {self.number}/{-1 if pages is None else pages}")

    def settle(self) -> None:
        """Flushes all pending stores to memory so all threads see them."""
        self._world.step(f"settle {self.number}")

    def look(self, component: str) -> str:
        """Returns the state of a component as human-readable text. `determino.COMPONENTS` lists component names."""
        return self._world._w.look(component, self.number)

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Machine) and self.number == other.number and self._world is other._world

    def __hash__(self) -> int:
        return hash(self.number)

    def __repr__(self) -> str:
        return f"<machine {self.number}>"


class Steps(NamedTuple):
    """Steps of one kind performed by a thread in the same call stack, outermost frame first."""
    thread: str
    kind: str
    calls: tuple[str, ...]
    steps: int


class Profile:
    """Profile of where a program's steps went, created by `World.profile`. Printed, it shows a table of the methods with the
    most steps. A step is not time: code taking many steps here may run quickly on a real JVM whose compiler optimizes much
    of it out."""

    def __init__(self, every: int = 1009):
        self._p = _Profile(every)

    @property
    def samples(self) -> list[Steps]:
        """All sampled step groups, most steps first. Kinds: "own", "load", "store", "swap", "fence", "lock", and "system"."""
        return [Steps(thread, kind, tuple(calls), steps) for thread, kind, calls, steps in self._p.steps()]

    @property
    def steps(self) -> int:
        """Estimated total step count based on the sampled steps."""
        return sum(s.steps for s in self.samples)

    def by(self, what: str = "method") -> dict[str, int]:
        """Aggregates steps by a key, most first: "method" (innermost call), "within" (each method including its callees),
        "thread", or "kind"."""
        ways: dict[str, Callable[[Steps], Iterable[str]]] = {
            "method": lambda s: s.calls[-1:], "within": lambda s: set(s.calls),
            "thread": lambda s: [s.thread], "kind": lambda s: [s.kind],
        }
        if what not in ways:
            raise ValueError(f"{what!r} is not one of {', '.join(ways)}")
        of: dict[str, int] = {}
        for s in self.samples:
            for name in ways[what](s):
                of[name] = of.get(name, 0) + s.steps
        return dict(sorted(of.items(), key=lambda i: (-i[1], i[0])))

    def save(self, path: str) -> None:
        """Saves the profile to a file for flame graph tools, with one line per stack: `thread;outer;inner steps`."""
        of: dict[str, int] = {}
        for s in self.samples:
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
        """Context manager that profiles steps executed by threads inside the block, however they are run:

            with world.profile() as p:
                world.run()
            print(p)

        Samples one of every `every` steps. The run matches one without profiling, and identical runs produce the same profile.
        Steps run via `World.step` and `Thread.step` are excluded."""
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
        """Creates a machine that runs a Java program.

        files: a directory of class files, a jar, or a class path of several separated by `os.pathsep`.
        class_path: names within that directory, separated by commas.
        memory: plain, x86, views, jam, arm, arm-8.0, arm-neoverse, armv7, or power; the last five also accept -interpreted or
            -mixed.
        jdk: directory of a JDK (version 21 or later), defaulting to JAVA_HOME. The machine uses the OS targeted by this JDK:
            Linux, macOS, or Windows 11.
        jvm: hotspot, or openj9 for OpenJ9's rules under the JDK's classes: monitor and notification order, reference handling,
            and JVM identity and messages. Requires JDK 21 or 25 for Linux.
        options: options for the `java` command, such as -Dname=value and module options.
        arguments: arguments passed to `main`.
        processors: number of processors reported to the program (default 4).
        bits: 32 for a 32-bit processor (x86 or ARM depending on `memory`). Forced to 32 with a 32-bit JDK or on armv7;
            requires a Linux JDK.
        ipv6: enables IPv6 with ::1 for localhost, as on most real machines.
        environment: environment variables returned by `System.getenv`, empty by default.
        quirks: JVM and system faults to enable or disable by name: {"c1-keeps-own-stores": False}. Unspecified quirks match
            the JDK release. `machine.quirks` lists them.
        seed: seed for values that vary between machines and runs, such as random numbers, identity hashes, and directory entry
            order. Without one, a world's second machine gets 1 and so on, so no two use the same seed.
        pace: nanoseconds elapsed per step. Defaults to 0: time stands still while anything can run, so a program that loops
            until elapsed time passes never ends.
        start: when True, starts the JVM up to the main class; when False, leaves the JVM unstarted.
        stack: maximum call depth per thread; 0 uses the interpreter stack capacity from `-Xss` in `options` or the default size.
        heap: maximum heap size in bytes; 0 uses `-Xmx` in `options` or one quarter of the machine's 8 GB.
        gc: whether `collect` can be called.
        disk: ext4, btrfs, or apfs filesystem rules for what survives a power failure, or None if all writes are durable at once."""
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
        """Creates a machine that runs a Java program in the real world, as `java` does, using this computer's files, network,
        clock, terminal, and environment from the Python process's current directory. File writes and network sends are real,
        and child processes are real OS processes. The JVM has not begun.

        Threads can still be held, stopped at a point, and inspected, but external side effects cannot be taken back. If
        `world.history = True` is set before running, external inputs are recorded. A `copy` of the world (or a saved and loaded
        world) then acts as a recording: it can go backward and forward along what was done without touching the real world. A
        world can have one such machine alongside machines of the usual kind. Supported on Linux and macOS with a JDK for this
        computer.

        class_path: as `java` takes it. Without `main`, specifies a jar with its own main class.
        pace: nanoseconds of processor time counted per step when queried by the program; the wall clock is the real one.
        processors: defaults to this computer's processor count. Other parameters match `java`."""
        n = self._w.real_java(class_path, main, memory, jdk, jvm, seed, gc, pace, list(options), list(arguments), processors or os.cpu_count() or 1)
        return Machine(self, n)

    def machine(self, name: Optional[str] = None) -> Machine:
        """Creates a Linux machine on which nothing runs yet, for scripted processes (`Machine.scripted_process`)."""
        return Machine(self, self._w.machine(name or f"m{self._w.machines}"))

    def toy(self, program: str, *, memory: str = "plain", name: Optional[str] = None) -> Machine:
        """A machine that runs a program of the small assembler."""
        return Machine(self, self._w.toy(name or f"m{self._w.machines}", memory, program))

    @property
    def machines(self) -> list[Machine]:
        return [Machine(self, n) for n in range(self._w.machines)]

    @property
    def threads(self) -> list[Thread]:
        """Live threads across all machines."""
        return [Thread(self, who) for who in self._w.threads() if not self._w.is_gone(who)]

    def run(self, until: object = None, *, hold: Iterable[Hold] = (), only: Iterable[Thread] = (),
            max_steps: int = 100_000_000, seconds: Optional[float] = None, turn: int = 10_000) -> Ended:
        """Runs in a plain schedule until a thread stands at one of the points, or nothing else can happen.

        until: a point, several points, or a dict mapping threads to their points.
        hold: what stands still: threads (with their unflushed stores) and any of "disk", "network", or "time". "disk" keeps
            unsynced writes unsafe instead of flushing pending disk work when idle (Linux gets to it within half a minute).
            "network" keeps sent socket data in flight until `step("arrive ...")` instead of delivering it at once. "time" stops
            time from advancing when idle (otherwise time advances for held threads too).
        only: holds all threads except these.
        max_steps: maximum number of steps, by default some half a minute of them, to stop a thread spinning for what never arrives.
        seconds: maximum time to advance when nothing else can happen. If threads only wait beyond that, the run `rests`:
            `seconds=1` for a program with a thread that checks every minute and does nothing else.
        turn: maximum steps a thread runs before the next thread gets a turn."""
        return self._runs(_points_of(until), hold, only, max_steps=max_steps, seconds=seconds, turn=turn)

    def _runs(self, points: list, hold: Iterable[Hold] = (), only: Iterable[Thread] = (), *, max_steps: int,
              seconds: Optional[float] = None, turn: int = 10_000) -> Ended:
        hold = list(hold)
        still = {h for h in hold if isinstance(h, str)}
        if unknown := still - {"disk", "network", "time"}:
            raise ValueError(f"{', '.join(sorted(unknown))}: expected a thread, \"disk\", \"network\", or \"time\"")
        told = [(who, p.words) for who, p in points]
        why, who, i, n = self._w.run([t.who for t in hold if not isinstance(t, str)], [t.who for t in only], told, turn, max_steps,
                                       0.0 if "time" in still else seconds, "network" not in still, "disk" not in still, self._profile and self._profile._p)
        return Ended(why, Thread(self, who) if who is not None else None, points[i][1] if i is not None else None, n)

    @property
    def history(self) -> bool:
        """Whether actions from now on are recorded so you can go back over them. Off initially. Script changes made outside
        steps and runs can be gone back over, but not into.

        With a machine in the real world (`real_java`), external inputs are recorded too. That world cannot go back itself, but
        a copy of it can while the real one continues. In the copy, `run` and `step` replay what was done to the end, following
        the original thread order."""
        return self._w.history

    @history.setter
    def history(self, on: bool) -> None:
        self._w.history = on

    def back_to(self, *points: object) -> Optional[Thread]:
        """Rewinds to the last time before now that a thread stood at one of the points (as `run` takes them), returning that
        thread: `world.back_to("store Box.ready")` rewinds to before the last write of it. Returns None if none occurred since
        history began, leaving the world as it was. Takes about as long as what was done since took."""
        return self._goes_to(points, False)

    def on_to(self, *points: object) -> Optional[Thread]:
        """Replays forward through rewound history to the next time a thread stands at one of the points, or to the end if None.
        Performing any other action replaces what was still to come."""
        return self._goes_to(points, True)

    def _goes_to(self, points: tuple, on: bool) -> Optional[Thread]:
        self._has_history()
        of = points[0] if len(points) == 1 else points
        found = self._w.goes_to([(who, p.words) for who, p in _points_of(of)], on)
        return found and Thread(self, found[0])

    def undo(self) -> bool:
        """Rewinds to before the last run, change, or sequence of single steps. Returns False if there is nothing to undo."""
        self._has_history()
        return self._w.undo()

    def redo(self) -> bool:
        """Replays forward past the last undone run, change, or sequence of steps. Returns False if there is nothing to redo."""
        self._has_history()
        return self._w.redo()

    def script(self) -> list[str]:
        """Returns a script of everything done since history began up to now, one line per action: a step in its own form,
        `run 1200 hold 0/0/2` for a run of that many steps, or `changed` for something else, such as putting a file on a disk."""
        self._has_history()
        return self._w.script()

    def follow(self, script: Iterable[str]) -> None:
        """Executes the lines of a script on a world matching the one it began with. Raises ValueError if a line cannot run here,
        after applying all lines before it."""
        self._w.follow(list(script))

    def _has_history(self) -> None:
        if not self._w.history:
            raise ValueError("no history recorded: set world.history = True before the steps you want to rewind")

    def possible_steps(self) -> list[str]:
        """Lists everything that can happen next, in the form `step` accepts."""
        return self._w.can()

    def step(self, step: str) -> None:
        if not self._w.step(step):
            raise ValueError(f"cannot happen now: {self._w.describe(step)}")

    def cut(self, a: Machine, b: Machine) -> None:
        """Drops all network traffic between two machines in both directions. For one way only, use `step("cut 0/1")` (from
        machine 0 to 1)."""
        self.step(f"cut {a.number}/{b.number}")
        self.step(f"cut {b.number}/{a.number}")

    def mend(self, a: Machine, b: Machine) -> None:
        self.step(f"mend {a.number}/{b.number}")
        self.step(f"mend {b.number}/{a.number}")

    def describe(self, step: str) -> str:
        return self._w.describe(step)

    @property
    def lossy(self) -> bool:
        """Whether a network packet can be lost."""
        return self._w.lossy

    @lossy.setter
    def lossy(self, lossy: bool) -> None:
        self._w.lossy = lossy

    def copy(self) -> World:
        w = World()
        w._w = self._w.copy()
        return w

    def same_as(self, other: World) -> bool:
        """Whether two worlds have identical state."""
        return self._w == other._w

    def save(self, path: str) -> None:
        """Saves the world to a file for `World.load` to read back, requiring the same version of determino and the same JDK.
        With `world.history`, everything available to rewind is saved too, so whoever loads it can go forward or backward from
        the same place. `determino.kept` manages saving and rebuilding automatically."""
        self._w.save(path)

    @staticmethod
    def load(path: str) -> World:
        _kept.reads(path)
        w = World()
        w._w = _World.load(path)
        return w
