"""A thread order that is recorded step by step, to be repeated on a JVM without determino."""
from __future__ import annotations

import enum
from typing import TYPE_CHECKING, Iterable, Iterator, NamedTuple, Optional

from ._errors import NotReached
from ._points import ENDS, Point, instruction, line as line_of
from ._thread import Thread

if TYPE_CHECKING:
    from ._world import Ended, World

JDK = ("java.", "javax.", "jdk.", "sun.", "com.sun.")

#: So many steps of a thread are looked at for a line at which it can be held in place of its beginning.
MOST_BEFORE_A_LINE = 20_000


class NotExportable(ValueError):
    """The format can't express this schedule."""


class Place(NamedTuple):
    """Where a thread stands: right before an instruction."""

    class_name: str
    method: str
    descriptor: str
    line: Optional[int]
    source: Optional[str]
    bytecode: int
    #: Whether this is the first instruction of its line, so that a statement before the line comes before it.
    starts_line: bool

    @property
    def point(self) -> Point:
        return instruction(f"{self.class_name}.{self.method}", self.bytecode)

    def __str__(self) -> str:
        return f"{self.class_name}.{self.method}:{self.line}" + ("" if self.starts_line else f", in the middle of the line (bytecode {self.bytecode})")


class Kind(enum.Enum):
    #: The thread comes to a place and is held there.
    GO = "runs to"
    #: The thread comes to a place and isn't held.
    PASS = "passes"
    #: The thread ends.
    END = "runs to its end"
    #: The thread comes to where it waits for something, such as a lock that another has. If it is woken, it is held until its next step.
    WAIT = "runs until it blocks"
    #: The thread is no longer held.
    RELEASE = "is released"


class Step(NamedTuple):
    """One step of a schedule. The steps are over in this order: a thread that comes to its place early waits there.

    place, times: for GO and PASS, where the thread comes to, and for which time since it left the place of its own step before, or since it began.
    line, line_times: the beginning of the program's line that the thread is in, if standing there is the same: the thread touches no shared
        memory from there to the place. None if it does. For a place in the JDK it is the line that calls it."""

    kind: Kind
    thread: str
    place: Optional[Place] = None
    times: int = 0
    line: Optional[Place] = None
    line_times: int = 0

    def __str__(self) -> str:
        words = " ".join(str(w) for w in (self.thread, self.kind.value, self.place) if w)
        return words + (f", time {self.times}" if self.times > 1 else "")


def _is_before_its_lock(thread: Thread) -> bool:
    """Whether it has called a `synchronized` method and is about to take the lock. A breakpoint in the method stops it after that."""
    return thread.calls[0].bytecode == 0 and thread.can_go and thread.next_step.startswith(("lock ", "try lock "))


def _is_in_a_call(thread: Thread) -> bool:
    """Whether it stands where no debugger can stop it: also in a native method, such as the one that swaps the value of an `AtomicInteger`."""
    return thread.calls[0].bytecode is None or _is_before_its_lock(thread)


def place_of(thread: Thread) -> Place:
    """Where the thread stands, or the call that brought it there if no debugger can stop it there."""
    calls = thread.calls[1:] if _is_before_its_lock(thread) else thread.calls
    call = next((c for c in calls if c.bytecode is not None), None)
    if call is None:
        raise NotExportable(f"{thread.name} is where no debugger can stop it, and no Java code called it: {thread.calls}")
    starts = bool(call.line) and thread.is_at(line_of(f"{call.class_name}.{call.method}", call.line))
    return Place(call.class_name, call.method, call.descriptor, call.line or None, call.source, call.bytecode, starts)


class Schedule:
    """A thread order, recorded step by step while it steers the world, that can be exported to a JVM without determino.

    `Schedule(world, "ann", "bob", main="shop.Till")` holds the threads named ann and bob from their beginning until a step moves them. All
    others run freely. `main` and `arguments` are what `World.java` was given. Each step runs in the world at once: `run_to`, `wait_for`,
    `run_until_blocked`, `run_to_end`, and `release`. After `complete()`, `to_jdi()` and `to_latches()` write the order as Java code.
    `print(schedule)` shows the steps."""

    def __init__(self, world: World, *threads: str, main: str, arguments: Iterable[str] = (), max_steps: Optional[int] = 1_000_000_000):
        """threads: the names of the threads that are held from their beginning. All others run freely until they are held. Two threads that
            the schedule mentions must not have the same name.
        main, arguments: what `World.java` was given, for a JVM to start the same program."""
        self.world, self.names, self.max_steps = world, threads, max_steps
        self.main, self.arguments = main, list(arguments)
        begun = world.machines[0].processes[0].begin_all(*threads) if threads else []
        self._held = {name: thread.who for name, thread in zip(threads, begun)}
        self._who = dict(self._held)
        #: Before each step: the world, and who was held then.
        self._before: list[tuple[World, dict[str, tuple[int, int, int]]]] = []
        self.is_stuck = False
        #: The threads that wait, by the number of that step, and those of these steps whose thread was woken while it was held.
        self._waiting: dict[str, int] = {}
        self.woken: set[int] = set()
        #: How many of the world's steps each step took.
        self._took: list[int] = []
        self.steps: list[Step] = []
        self.console: Optional[str] = None

    def run_to(self, name: str, until: object) -> Place:
        """Waits until this thread comes to the point, and holds it there. The others that are held stand still meanwhile."""
        return self._to_a_place(Kind.GO, name, until)

    def wait_for(self, name: str, until: object) -> Place:
        """Waits until this thread, which isn't held, comes to the point. It goes on with the next step."""
        if name in self._held:
            raise ValueError(f"{name} is held: use run_to, then release")
        return self._to_a_place(Kind.PASS, name, until)

    def run_to_end(self, name: str) -> None:
        """Lets this thread, which is held, run to its end."""
        self._must_be_held(name)
        self._note()
        thread = Thread(self.world, self._held.pop(name))
        ended = self.world.run(until={thread: ENDS}, hold=self._others(self.world, name, self._held), max_steps=self.max_steps)
        if ended.thread is None and not thread.is_gone:
            raise NotReached(f"{name} doesn't come to its end: {ended}\n{self.world.where()}")
        self._took.append(ended.steps)
        self.steps.append(Step(Kind.END, name))

    def run_until_blocked(self, name: str) -> None:
        """Lets this thread, which is held, go on alone until it waits: for a lock, a notification, another thread, or the time. If another thread
        wakes it, it is held where it is until its next step."""
        self._must_be_held(name)
        self._note()
        thread = Thread(self.world, self._who[name])
        ended = self.world.run(only=[thread], hold=["time"], max_steps=self.max_steps)
        if thread.is_gone or ended.reason == "limit":
            raise NotReached(f"{name} doesn't wait: {'it ran to its end, use run_to_end' if thread.is_gone else ended}")
        self._waiting[name] = len(self.steps)
        self._took.append(ended.steps)
        self.steps.append(Step(Kind.WAIT, name))

    def release(self, name: str) -> None:
        """Lets this thread run freely from now on."""
        self._must_be_held(name)
        self._note()
        del self._held[name]
        self._took.append(0)
        self.steps.append(Step(Kind.RELEASE, name))

    def complete(self) -> str:
        """Lets all threads go on, and returns what the program has printed. If it can't end, `is_stuck` is true. If the order
        of the remaining threads matters, `run_to_end` them one by one first."""
        self._see_who_was_woken()
        self.world.run(max_steps=self.max_steps)
        self.console = self.world.machines[0].console
        self.is_stuck = self.world.machines[0].status is None
        return self.console

    def _lines_of(self, name: str) -> Iterator[Place]:
        """The lines of the program that a thread held from its beginning comes to until its first step is over, or it takes a lock."""
        number = next((n for n, step in enumerate(self.steps) if step.thread == name), None)
        world = (self.world if number is None else self._before[number][0]).copy()
        place = None if number is None else self.steps[number].place
        thread, last = Thread(world, self._who[name]), None
        for _ in range(MOST_BEFORE_A_LINE):
            if thread.is_gone or not thread.can_go:
                return
            if thread.calls and thread.calls[0].bytecode is not None and not thread.calls[0].class_name.startswith(JDK):
                if _is_before_its_lock(thread):
                    return    # A thread that waits at a line after this has the lock.
                here = place_of(thread)
                if here.starts_line and here[:4] != last:
                    last = here[:4]
                    yield here
            if place and thread.is_at(place.point):
                return
            thread.step()

    def _before_line(self, name: str, line: Place) -> list[str]:
        """What the thread shares with the other threads held from their beginnings on its way from its own to this line, in words."""
        start = self._before[0][0] if self._before else self.world
        mine = Thread(start, self._who[name]).accesses(line.point)
        return [str(conflict) for other in self.names if other != name for conflict in
                mine.conflicts_with(Thread(start, self._who[other]).accesses(ENDS))]

    def _must_be_held(self, name: str) -> None:
        if name not in self._held:
            raise ValueError(f"{name} is not held; held are: {', '.join(self._held) or 'none'}")

    def _see_who_was_woken(self) -> None:
        self.woken |= {n for name, n in self._waiting.items() if name in self._held and Thread(self.world, self._held[name]).can_go}

    def _note(self) -> None:
        self._see_who_was_woken()
        self._before.append((self.world.copy(), dict(self._held)))

    @staticmethod
    def _others(world: World, name: str, held: dict[str, tuple[int, int, int]]) -> list[Thread]:
        return [Thread(world, who) for other, who in held.items() if other != name]

    def _to(self, world: World, name: str, until: object, held: dict[str, tuple[int, int, int]], max_steps: Optional[int]) -> Ended:
        return world.run(until, when=lambda t: t.name == name, hold=self._others(world, name, held), next_hit=True, max_steps=max_steps)

    def _to_a_place(self, kind: Kind, name: str, until: object) -> Place:
        self._note()
        ended = self._to(self.world, name, until, self._before[-1][1], self.max_steps)
        if ended.thread is None:
            raise NotReached(f"{name} doesn't come to {until}: {ended}\n{self.world.where()}")
        self._who[name] = ended.thread.who
        if kind is Kind.GO:
            self._held[name] = ended.thread.who
        place = place_of(ended.thread)
        self._took.append(ended.steps)
        if _is_in_a_call(ended.thread):
            place = self._call(name, place, until)
        line = self._line_before(name, place, ended.thread)
        self.steps.append(Step(kind, name, place, self._times(name, place), line, self._times(name, line) if line else 0))
        return place

    def _arrivals(self, name: str, until: object) -> Iterator[World]:
        """Copies of the world, each time that the thread comes to a point since its own step before the last one."""
        first = next((n + 1 for n in reversed(range(len(self.steps))) if self.steps[n].thread == name and self.steps[n].place), 0)
        for number, ((before, held), steps) in enumerate(zip(self._before[first:], self._took[first:]), first):
            # In a step in which it waits, a thread goes on alone; the last step isn't in the list yet.
            step = self.steps[number] if number < len(self.steps) else None
            if step and step.thread != name and (step.kind is Kind.WAIT or name in held):
                continue
            world = before.copy()
            if step and step.kind is Kind.WAIT:
                only = [Thread(world, self._who[name])]
                while (ended := world.run(until, only=only, hold=["time"], next_hit=True, max_steps=steps)).thread:
                    steps -= ended.steps
                    yield world
                continue
            while (ended := self._to(world, name, until, held, steps)).thread:
                steps -= ended.steps
                yield world

    def _call(self, name: str, place: Place, until: object) -> Place:
        """The place of the call, if holding the thread there is the same."""
        found = None
        for world in self._arrivals(name, place.point):
            found = world.copy()
        if found is None:
            raise NotExportable(f"{name} was already in the call at {place} when this step began")
        thread = Thread(found, self._who[name])
        accesses = thread.accesses(*([until] if isinstance(until, (str, Point)) else until))
        if not accesses.reached or accesses.places:
            raise NotExportable(f"{name} has touched shared memory in the call at {place}")
        return place_of(thread)

    def _times(self, name: str, place: Place) -> int:
        return sum(1 for _ in self._arrivals(name, place.point))

    def _line_before(self, name: str, place: Place, stopped: Thread) -> Optional[Place]:
        """The beginning of the program's line, if the thread came from there to the place without touching shared memory."""
        if place.starts_line and not place.class_name.startswith(JDK):
            return place
        own = next((c for c in stopped.calls if c.line and not c.class_name.startswith(JDK)), None)
        if own is None:
            return None
        found = None
        for world in self._arrivals(name, line_of(f"{own.class_name}.{own.method}", own.line)):
            found = world.copy()
        if found is None:
            return None
        thread = Thread(found, self._who[name])
        accesses = thread.accesses(place.point)
        return place_of(thread) if accesses.reached and not accesses.places else None

    def __str__(self) -> str:
        return "\n".join(f"{n}. {step}" for n, step in enumerate(self.steps, 1))

    def to_jdi(self, expected: Optional[str] = None, output_contains: Optional[str] = None) -> str:
        """Returns the source of `Replay.java`. It starts the unchanged program in a JVM of its own, and repeats this order with breakpoints,
        through the Java Debug Interface: `java Replay.java CLASSPATH`.

        expected: what the program should have printed, if this order shows a bug.
        output_contains: the part of the output that shows the bug, for a program that also prints what differs from run to run, such as the time of
            day. Without it, the whole output is compared."""
        from . import _jdi
        return _jdi.write(self, expected, output_contains)

    def to_latches(self, sources: str, expected: Optional[str] = None) -> dict[str, str]:
        """Returns three files by name: a class with a `CountDownLatch` for each stop, a patch that adds the calls to the program, and a JUnit
        test. Raises NotExportable if a latch before a line can't create this order.

        sources: the folder of the program's Java files.
        expected: what the program should have printed. The test fails until the bug is fixed. Without it, the test expects what the program
            printed in this order."""
        from . import _latches
        return _latches.write(self, sources, expected)
