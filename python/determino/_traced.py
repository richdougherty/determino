"""For looking through a large program: races of one package, a list of the times a point is reached, and one run for each of them
with that thread held until the others are idle."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any, Callable, Iterable, NamedTuple, Optional, Union

from ._compared import Compared, came_to
from ._points import Point

if TYPE_CHECKING:
    from ._thread import Thread
    from ._world import LostUpdate, Race, World


def _class_of(location: str) -> str:
    """The class of `pkg.Class.method:12` or of `pkg.Class.method:12 from other.Class.m:3`, for each of the two places."""
    return " ".join(part.rsplit(".", 1)[0] for part in location.split(" from "))


def in_package(package: str, name: str, *locations: str) -> bool:
    """Whether a value or one of the places of its accesses lies in a package, or in a class if that is what is named: `org.example` takes `org.example.Till.balance`,
    `org.example.sub.Other@12.count`, and an access at `java.util.ArrayList.add:457 from org.example.Till.pay:8`."""
    package = package.rstrip(".")
    prefix = package + "."
    return name.startswith(prefix) or any(word == package or word.startswith(prefix)
                                          for location in locations for word in _class_of(location).split())


def uncaught(world: World) -> list[str]:
    """What each console says of threads that ended with an exception. A program that stopped early has few races to show."""
    return [line for machine in world.machines for line in machine.console.splitlines() if line.startswith("Exception in thread ")]


def races_report(races: list[Race], updates: list[LostUpdate], uncaught: Iterable[str] = ()) -> str:
    """Races and lost updates as lines, one for each field and pair of places, the most frequent last. Objects of one class count as one
    field: `Till@179784.balance` and `Till@179800.balance` are both `Till.balance`. After them, the exceptions that ended a thread."""
    def field(name: str) -> str:
        head, at, rest = name.partition("@")
        return head + rest[rest.index("."):] if at and "." in rest else name

    def place(location: str) -> str:
        return location.split(" from ")[0]

    counted: dict[tuple[str, str], int] = {}
    for race in races:
        key = (field(race.name), f"{race.first.op} at {place(race.first.location)} | {race.second.op} at {place(race.second.location)}")
        counted[key] = counted.get(key, 0) + race.times
    lines = [f"{times:6d}  {name}: {places}" for (name, places), times in sorted(counted.items(), key=lambda kv: kv[1])]
    lines.append(f"{len(counted)} kind{'s' * (len(counted) != 1)} of data race")
    seen = set()
    for update in updates:
        key = (field(update.name), f"load at {place(update.load.location)}, store at {place(update.store.location)}, "
                                   f"another's store at {place(update.other.location)}")
        if key not in seen:
            seen.add(key)
            lines.append(f"        {key[0]}: {key[1]}")
    lines.append(f"{len(seen)} update{'s' * (len(seen) != 1)} that can be lost")
    lines += [f"uncaught exception, so the report may be incomplete: {line}" for line in uncaught]
    return "\n".join(lines)


class Hit(NamedTuple):
    """One time a thread reached a point in a run: an entry of `World.trace`.

    number: which time it was, from 1; `World.each_delayed_hit` counts the same way.
    thread: the name of the thread, if it has one.
    location: where it stood.
    step: how many steps the run had taken from where the trace began.
    shown: what `show` returned for it, or the exception it raised, in words."""

    number: int
    thread: Optional[str]
    location: str
    step: int
    shown: object

    def __str__(self) -> str:
        shown = "" if self.shown is None else f"  {self.shown}"
        return f"{self.number:4d}  step {self.step:<9d} {self.thread or '?':<24} {self.location}{shown}"


def trace(world: World, until: object, show: Optional[Callable[[Thread], object]], when: Optional[Callable[[Thread], object]],
          most: int, options: dict[str, Any]) -> list[Hit]:
    walker = world.copy()
    hits: list[Hit] = []
    number = steps = 0
    while len(hits) < most:
        ended = walker.run(until, next_hit=number > 0, **options)
        steps += ended.steps
        if ended.thread is None:
            break
        number += 1
        thread = ended.thread
        if when is not None and not when(thread):
            continue
        calls = thread.calls
        shown = None if show is None else came_to(lambda: show(thread))
        hits.append(Hit(number, thread.name, str(calls[0]) if calls else "?", steps, shown))
    return hits


class Sweep(NamedTuple):
    """Which hits of a point get a run of their own, and what is told of them: the options that the sweeps share."""

    point: Union[Point, str]
    when: Optional[Callable[[Thread], object]]
    show: Optional[Callable[[Thread], object]]
    shard: tuple[int, int]
    on_run: Optional[Callable[[Any], object]]
    most: int
    max_steps: int


def _in_brackets(shown: object) -> str:
    return "" if shown is None else f" ({shown})"


class DelayedHit(NamedTuple):
    """A run in which one thread was held at a point until the others were idle, and its outcome: an entry of `DelayedHits.runs`.

    number: which time the point was reached in the run without a delay, from 1, as `World.trace` counts.
    thread: the name of the thread that was held, if it has one.
    location: where it stood.
    outcome: what `outcome` returned for this run, or its exception in words.
    other_steps: how many steps the other threads took while it was held. A run with many more than the others had threads that were busy
    all the while, such as two that send each other the same message again and again, even if its outcome is the baseline's.
    shown: what `show` returned for the thread at the point.
    blocked_threads: the names of the threads that could not go on at the end of the delay, because they waited for a lock of the held thread, or for
    a lock of a thread that did."""

    number: int
    thread: Optional[str]
    location: str
    outcome: object
    other_steps: int
    shown: object = None
    blocked_threads: tuple[str, ...] = ()

    def __str__(self) -> str:
        return f"{self._held()}: {self.outcome!r}"

    def _held(self) -> str:
        return f"hit {self.number}, {self.thread or 'a thread'} held at {self.location}{_in_brackets(self.shown)}"


class DelayedHits(Compared[DelayedHit]):
    """The results of `World.each_delayed_hit`: `baseline`, the outcome without a wait; `runs`, one for each time the point was reached;
    `different`, those whose outcome is not the baseline's; `outliers`, those in which the other threads stayed busy; `blocking_hits`, those in
    which the held thread had a lock that others waited for. Printed, it lists the different ones and the outliers, and counts the blocking
    ones."""

    def __init__(self, baseline: object, runs: list[DelayedHit], cut: bool, max_steps: int):
        super().__init__(baseline, runs)
        #: Whether the point was reached more often than `most`, so that later times were not tried.
        self.cut = cut
        self._max_steps = max_steps

    @property
    def outliers(self) -> list[DelayedHit]:
        """The runs in which the other threads used up `max_steps` while one was held, or took more than ten million steps and more than
        ten times the median of these runs. Their threads may repeat something without a pause, such as a message that is sent again
        at once until the late one arrives. The outcome need not show that."""
        steps = sorted(run.other_steps for run in self.runs)
        usual = steps[len(steps) // 2] if steps else 0
        return [run for run in self.runs if run.other_steps >= self._max_steps or run.other_steps > 10 * max(usual, 1_000_000)]

    @property
    def blocking_hits(self) -> list[DelayedHit]:
        """The runs in which the held thread had a lock that other threads waited for (`DelayedHit.blocked_threads`). They could not go on during the
        delay, so such a run says little about this hit arriving late. Choose a point before the lock is taken or after it is released."""
        return [run for run in self.runs if run.blocked_threads]

    def __str__(self) -> str:
        lines = [f"{len(self.runs)} run{'s' * (len(self.runs) != 1)} with one hit delayed, {self._differ()}"
                 + (", and the point was reached more often than was tried (most)" if self.cut else "")]
        lines += [f"  {run}" for run in self.different]
        lines += [f"  {run._held()}: other threads took {run.other_steps:,} steps" for run in self.outliers]
        if blocking := self.blocking_hits:
            names = list(dict.fromkeys(name for run in blocking for name in run.blocked_threads))
            lines.append(f"  in {len(blocking)} of {len(self.runs)} runs, the delayed thread held a lock that other threads waited for (blocking_hits): "
                         f"{_some([str(run.number) for run in blocking], 'hit')}; {_some(names, 'thread')}")
        return "\n".join(lines)


def _some(words: list[str], what: str) -> str:
    more = f" and {len(words) - 5} more" if len(words) > 5 else ""
    return f"{what}{'s' * (len(words) != 1)} {', '.join(words[:5])}{more}"


def _blocked_by(world: World, held: Thread) -> tuple[str, ...]:
    """The threads that wait for a lock of this one, or for a lock of one that does."""
    waits = [(w.thread, w.owner.who) for w in world.thread_states() if w.owner is not None]
    found: dict[tuple[int, int, int], str] = {}
    owners = {held.who}
    while owners:
        new = {t.who: t.name or "/".join(map(str, t.who)) for t, owner in waits if owner in owners and t.who not in found and t.who != held.who}
        found.update(new)
        owners = set(new)
    return tuple(found.values())


class ThrownException(NamedTuple):
    """A run in which one thread threw an exception at a point, and its outcome: an entry of `ThrownExceptions.runs`.

    number: which time the point was reached in the run without the exception, from 1, as `World.trace` counts.
    thread: the name of the thread, if it has one.
    location: where it stood.
    outcome: what `outcome` returned for this run, or its exception in words.
    shown: what `show` returned for the thread at the point."""

    number: int
    thread: Optional[str]
    location: str
    outcome: object
    shown: object = None

    def __str__(self) -> str:
        return f"hit {self.number}, {self.thread or 'a thread'} at {self.location}{_in_brackets(self.shown)}: {self.outcome!r}"


class ThrownExceptions(Compared[ThrownException]):
    """The results of `World.each_thrown_exception`: `baseline`, the outcome without an exception; `runs`, one for each time the point was
    reached; `different`, those whose outcome is not the baseline's. Printed, it lists the different ones."""

    def __init__(self, baseline: object, runs: list[ThrownException], cut: bool, exception: str):
        super().__init__(baseline, runs)
        #: Whether the point was reached more often than `most`, so that later times were not tried.
        self.cut = cut
        self._exception = exception

    def __str__(self) -> str:
        lines = [f"{len(self.runs)} run{'s' * (len(self.runs) != 1)} with {self._exception} thrown, one per run, {self._differ()}"
                 + (", and the point was reached more often than was tried (most)" if self.cut else "")]
        return "\n".join(lines + [f"  {run}" for run in self.different])


def each_delayed_hit(world: World, sweep: Sweep, outcome: Callable[[World], object], seconds: Optional[float], detach: bool,
                     return_value: object) -> DelayedHits:
    def delayed(late: World, thread: Thread, shown: object, *where: Any) -> DelayedHit:
        steps: list[int] = []
        blocked: list[str] = []
        if detach:
            thread = thread.detach_call(return_value)

        def run() -> object:
            steps.append(late.run(hold=[thread], seconds=seconds, max_steps=sweep.max_steps).steps)
            blocked.extend(_blocked_by(late, thread))
            return outcome(late)

        return DelayedHit(*where, came_to(run), sum(steps), shown, tuple(blocked))

    baseline = came_to(lambda: outcome(world.copy()))
    return DelayedHits(baseline, *_each_hit(world, sweep, delayed), sweep.max_steps)


def each_thrown_exception(world: World, sweep: Sweep, outcome: Callable[[World], object], exception: str,
                          message: Optional[str]) -> ThrownExceptions:
    def thrown(copy: World, thread: Thread, shown: object, *where: Any) -> ThrownException:
        thread.throw_exception(exception, message)
        return ThrownException(*where, came_to(lambda: outcome(copy)), shown)

    baseline = came_to(lambda: outcome(world.copy()))
    return ThrownExceptions(baseline, *_each_hit(world, sweep, thrown), exception)


def _each_hit(world: World, sweep: Sweep, happens: Callable[..., Any]) -> tuple[list[Any], bool]:
    """What `happens` returns for each hit that the sweep wants, and whether there were more than `most`. It gets a copy of the world at
    that moment, the thread, what `show` says of it, the hit's number, the thread's name and where it stands."""
    part, parts = sweep.shard
    if not 1 <= part <= parts:
        raise ValueError(f"invalid shard {sweep.shard}: expected (index, total) with 1 <= index <= total")
    runs: list[Any] = []
    # Walks one copy from hit to hit; at each wanted hit, it happens to a copy of that moment.
    walker = world.copy()
    number = wanted = 0
    while True:
        ended = walker.run(sweep.point, next_hit=number > 0, max_steps=sweep.max_steps)
        if ended.thread is None:
            return runs, False
        number += 1
        if sweep.when is not None and not sweep.when(ended.thread):
            continue
        wanted += 1
        if (wanted - part) % parts != 0:
            continue
        if len(runs) == sweep.most:
            return runs, True
        copy = walker.copy()
        thread = next(t for t in copy.threads if t.who == ended.thread.who)
        calls = thread.calls
        show = sweep.show
        shown = None if show is None else came_to(lambda: show(thread))
        runs.append(happens(copy, thread, shown, number, thread.name, str(calls[0]) if calls else "?"))
        if sweep.on_run is not None:
            sweep.on_run(runs[-1])
