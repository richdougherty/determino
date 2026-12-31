"""A run for each call of a method, in which that one call does nothing, or is made twice."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any, Callable, NamedTuple, Optional

from ._compared import Compared, came_to
from ._traced import Sweep, _each_hit, _in_brackets

if TYPE_CHECKING:
    from ._thread import Thread
    from ._world import World


class AlteredCall(NamedTuple):
    """A run in which one call was skipped or made twice, and its outcome: an entry of `AlteredCalls.runs`.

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


class AlteredCalls(Compared[AlteredCall]):
    """The results of `World.each_skipped_call` and `World.each_repeated_call`: `baseline`, the outcome without a change; `runs`, one for
    each call; `different`, those whose outcome is not the baseline's. Printed, it lists the different ones."""

    def __init__(self, baseline: object, runs: list[AlteredCall], cut: bool, how: str):
        super().__init__(baseline, runs)
        #: Whether the point was reached more often than `most`, so that later times were not tried.
        self.cut = cut
        self._how = how

    def __str__(self) -> str:
        lines = [f"{len(self.runs)} run{'s' * (len(self.runs) != 1)} with one call {self._how}, {self._differ()}"
                 + (", and the point was reached more often than was tried (most)" if self.cut else "")]
        return "\n".join(lines + [f"  {run}" for run in self.different])


def each_altered_call(world: World, sweep: Sweep, outcome: Callable[[World], object], how: str,
                      alters: Callable[[Thread], None]) -> AlteredCalls:
    def altered(copy: World, thread: Thread, shown: object, *where: Any) -> AlteredCall:
        alters(thread)
        return AlteredCall(*where, came_to(lambda: outcome(copy)), shown)

    baseline = came_to(lambda: outcome(world.copy()))
    return AlteredCalls(baseline, *_each_hit(world, sweep, altered), how)
