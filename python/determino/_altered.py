"""A run for each time a thread reaches a point, with something done to the thread there: its call does nothing, or is made twice."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any, Callable, NamedTuple, Optional

from ._compared import HitRuns, came_to
from ._traced import Sweep, _each_hit, _in_brackets

if TYPE_CHECKING:
    from ._thread import Thread
    from ._world import World


class AlteredHit(NamedTuple):
    """A run in which something was done to a thread at a point, such as one call skipped, and its outcome: an entry of `AlteredHits.runs`.

    number: which time the point was reached in the run without a change, from 1, as `World.trace` counts.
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


class AlteredHits(HitRuns[AlteredHit]):
    """The results of `World.each_altered_hit`, `World.each_skipped_call` and `World.each_repeated_call`: `baseline`, the outcome without a change; `runs`, one for
    each hit; `different`, those whose outcome is not the baseline's; `cut`, whether there were more hits than `most`; `unreached`, why
    there was none, or None. Printed, it lists the different ones."""

    def __init__(self, baseline: object, runs: list[AlteredHit], cut: bool, unreached: Optional[str], how: str):
        super().__init__(baseline, runs, cut, unreached)
        self._how = how

    def __str__(self) -> str:
        return "\n".join(self._shown(f"one {self._how}"))


def each_altered_hit(world: World, sweep: Sweep, outcome: Callable[[World], object], how: str,
                     alters: Callable[[Thread], object]) -> AlteredHits:
    def altered(copy: World, thread: Thread, shown: object, *where: Any) -> AlteredHit:
        alters(thread)
        return AlteredHit(*where, came_to(lambda: outcome(copy)), shown)

    baseline = came_to(lambda: outcome(world.copy()))
    return AlteredHits(baseline, *_each_hit(world, sweep, altered), how)
