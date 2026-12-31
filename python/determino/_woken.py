"""A run for each time a thread waits, in which that wait ends at once for no reason, as Java allows."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any, Callable, Optional

from ._altered import AlteredHit, AlteredHits
from ._compared import came_to
from ._names import JDK
from ._points import blocks
from ._traced import Sweep, _each_hit, in_package

if TYPE_CHECKING:
    from ._thread import Thread
    from ._values import Call
    from ._world import World

#: The native methods that can return for no reason: `wait0` is `wait` in JDK 17 and before.
WAITS = {("java.lang.Object", "wait0"), ("java.lang.Object", "wait"), ("jdk.internal.misc.Unsafe", "park")}


def _of_the_program(thread: Thread) -> Optional[Call]:
    """The innermost call that is not the JDK's, of a thread in such a wait. None if there is none."""
    calls = thread.calls
    if not calls or (calls[0].class_name, calls[0].method) not in WAITS:
        return None
    return next((call for call in calls if call.class_name and not call.class_name.startswith(JDK)), None)


def each_spurious_wakeup(world: World, sweep: Sweep, outcome: Callable[[World], object], package: Optional[str]) -> AlteredHits:
    def is_wanted(thread: Thread) -> bool:
        call = _of_the_program(thread)
        return call is not None and (package is None or in_package(package, "", str(call))) and (sweep.when is None or bool(sweep.when(thread)))

    def woken(copy: World, thread: Thread, shown: object, number: int, name: Optional[str], _: Any) -> AlteredHit:
        where = str(_of_the_program(thread))
        thread.spurious_wakeup()
        return AlteredHit(number, name, where, came_to(lambda: outcome(copy)), shown)

    baseline = came_to(lambda: outcome(world.copy()))
    runs, cut, _ = _each_hit(world, sweep._replace(point=blocks(), when=is_wanted), woken)
    of = f" in {package}" if package else ""
    return AlteredHits(baseline, runs, cut, None if runs else f"no thread waited{of} in Object.wait or LockSupport.park", "spurious wake-up")
