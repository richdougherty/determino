"""A run for each time a program reads the wall clock, with the clock changed just before."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any, Callable, NamedTuple, Optional

from ._compared import Compared, came_to
from ._names import JDK
from ._points import text
from ._traced import Sweep, _each_hit, _in_brackets, in_package

if TYPE_CHECKING:
    from ._thread import Thread
    from ._values import Call
    from ._world import World

#: The step of `System.currentTimeMillis`, `Instant.now`, `new Date()` and all others.
READS = text("clock(real)")


class ClockShift(NamedTuple):
    """A run in which the wall clock was changed just before one read of it, and its outcome: an entry of `ClockShifts.runs`.

    number: which read of the wall clock it was in the run without a change, from 1. Reads that were left out count too.
    thread: the name of the thread that read it, if it has one.
    location: where it stood in the innermost method that is not the JDK's, such as `shop.Lease.isValid:15`.
    outcome: what `outcome` returned for this run, or its exception in words.
    shown: what `show` returned for the thread at the read."""

    number: int
    thread: Optional[str]
    location: str
    outcome: object
    shown: object = None

    def __str__(self) -> str:
        return f"read {self.number}, {self.thread or 'a thread'} at {self.location}{_in_brackets(self.shown)}: {self.outcome!r}"


class ClockShifts(Compared[ClockShift]):
    """The results of `World.each_clock_shift`: `baseline`, the outcome without a change of the clock; `runs`, one for each read;
    `different`, those whose outcome is not the baseline's. Printed, it lists the different ones."""

    def __init__(self, baseline: object, runs: list[ClockShift], cut: bool, seconds: float):
        super().__init__(baseline, runs)
        #: Whether there were more reads than `most`, so that later ones were not tried.
        self.cut = cut
        self._seconds = seconds

    def __str__(self) -> str:
        lines = [f"{len(self.runs)} run{'s' * (len(self.runs) != 1)} with the wall clock shifted by {self._seconds:+g} s at one read each, "
                 + self._differ() + (", and there were more reads than were tried (most)" if self.cut else "")]
        return "\n".join(lines + [f"  {run}" for run in self.different])


#: The native methods that give the time to a program. On macOS the JVM reads this clock for a wait with a timeout as well.
GIVES_THE_TIME = {("java.lang.System", "currentTimeMillis"), ("jdk.internal.misc.VM", "getNanoTimeAdjustment")}


def _of_the_program(thread: Thread) -> Optional[Call]:
    """The innermost call that is not the JDK's or the JVM's own. None if there is none, or if a class of the JDK's is only being
    initialized on its behalf: `java.time.Clock` reads the clock for itself then."""
    calls = thread.calls
    if not calls or (calls[0].class_name, calls[0].method) not in GIVES_THE_TIME:
        return None
    for call in calls:
        if call.class_name and not call.class_name.startswith(JDK):
            return call
        if str(call).startswith("initialization of "):
            return None
    return None


def each_clock_shift(world: World, sweep: Sweep, seconds: float, outcome: Callable[[World], object], package: Optional[str]) -> ClockShifts:
    if not seconds:
        raise ValueError("the clock has to be shifted by some seconds: more than 0 for forward, less for back")

    def is_wanted(thread: Thread) -> bool:
        call = _of_the_program(thread)
        return call is not None and (package is None or in_package(package, "", str(call))) and (sweep.when is None or bool(sweep.when(thread)))

    def shifted(copy: World, thread: Thread, shown: object, number: int, name: Optional[str], _: Any) -> ClockShift:
        where = str(_of_the_program(thread))
        thread.machine.shift_wall_clock(seconds)
        return ClockShift(number, name, where, came_to(lambda: outcome(copy)), shown)

    baseline = came_to(lambda: outcome(world.copy()))
    runs, cut, _ = _each_hit(world, sweep._replace(when=is_wanted), shifted)
    return ClockShifts(baseline, runs, cut, seconds)
