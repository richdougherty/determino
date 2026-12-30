"""For looking through a large program: races of one package, a list of the times a point is reached, and one run for each of them
with that thread held until the others are idle."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any, Callable, NamedTuple, Optional, Union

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


def races_report(races: list[Race], updates: list[LostUpdate]) -> str:
    """Races and lost updates as lines, one for each field and pair of places, the most frequent last. Objects of one class count as one
    field: `Till@179784.balance` and `Till@179800.balance` are both `Till.balance`."""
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


class DelayedHit(NamedTuple):
    """A run in which one thread was held at a point until the others were idle, and its outcome: an entry of `DelayedHits.runs`.

    number: which time the point was reached in the run without a delay, from 1, as `World.trace` counts.
    thread: the name of the thread that was held, if it has one.
    location: where it stood.
    outcome: what `outcome` returned for this run, or its exception in words."""

    number: int
    thread: Optional[str]
    location: str
    outcome: object

    def __str__(self) -> str:
        return f"hit {self.number}, {self.thread or 'a thread'} held at {self.location}: {self.outcome!r}"


class DelayedHits(Compared[DelayedHit]):
    """The results of `World.each_delayed_hit`: `baseline`, the outcome without a wait; `runs`, one for each time the point was reached;
    `different`, those whose outcome is not the baseline's. Printed, it lists the different ones."""

    def __init__(self, baseline: object, runs: list[DelayedHit], cut: bool):
        super().__init__(baseline, runs)
        #: Whether the point was reached more often than `most`, so that later times were not tried.
        self.cut = cut

    def __str__(self) -> str:
        lines = [f"{len(self.runs)} run{'s' * (len(self.runs) != 1)} with one hit delayed, {self._differ()}"
                 + (", and the point was reached more often than was tried (most)" if self.cut else "")]
        return "\n".join(lines + [f"  {run}" for run in self.different])


def each_delayed_hit(world: World, point: Union[Point, str], outcome: Callable[[World], object], when: Optional[Callable[[Thread], object]],
              seconds: Optional[float], most: int, max_steps: int) -> DelayedHits:
    baseline = came_to(lambda: outcome(world.copy()))
    runs: list[DelayedHit] = []
    # Walks one copy from hit to hit without a wait; at each wanted hit, a copy of that moment gets the wait.
    walker = world.copy()
    number, cut = 0, False
    while True:
        ended = walker.run(point, next_hit=number > 0, max_steps=max_steps)
        if ended.thread is None:
            break
        number += 1
        if when is not None and not when(ended.thread):
            continue
        if len(runs) == most:
            cut = True
            break
        late = walker.copy()
        thread = next(t for t in late.threads if t.who == ended.thread.who)
        calls = thread.calls
        location = str(calls[0]) if calls else "?"
        name = thread.name

        def run(late: World = late, thread: Thread = thread) -> object:
            late.run(hold=[thread], seconds=seconds, max_steps=max_steps)
            return outcome(late)

        runs.append(DelayedHit(number, name, location, came_to(run)))
    return DelayedHits(baseline, runs, cut)
