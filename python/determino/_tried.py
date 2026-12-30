"""What becomes of a data race or a possible lost update when its threads take turns in another order: `World.try_race`."""
from __future__ import annotations

import re
from typing import TYPE_CHECKING, Callable, NamedTuple, Optional, Union

from ._compared import Compared, came_to
from ._thread import Thread

if TYPE_CHECKING:
    from ._world import Access, LostUpdate, Race, World


class TriedOrder(NamedTuple):
    """A run in which a thread was held right before one of its accesses, while others went on.

    thread: the name of the thread that was held.
    place: where it was held: `before its store at shop.Till.pay:15`, or for a lost update `between its load at ... and its store
        at ...`.
    others: what the others did meanwhile: `past the other access`, or `until they all wait`: for the held thread, for one another, or for
        time to pass.
    outcome: what the run came to. None if the order was not reached.
    unreached: why the order was not reached, in words, or None."""

    thread: str
    place: str
    others: str
    outcome: object
    unreached: Optional[str] = None

    def __str__(self) -> str:
        end = f"not reached: {self.unreached}" if self.unreached else repr(self.outcome)
        return f"{self.thread} held {self.place}, the others go {self.others}: {end}"


class TriedRace(Compared[TriedOrder]):
    """The results of `World.try_race`.

    race: the `Race` or `LostUpdate`.
    baseline: the outcome with no thread held.
    runs: a `TriedOrder` for each order tried.
    different: those of `runs` that came about and whose outcome differs from the baseline.

    `print` shows the race, the baseline, and every order with its outcome."""

    def __init__(self, race: Union[Race, LostUpdate], baseline: object, runs: list[TriedOrder]):
        super().__init__(baseline, runs)
        self.race = race

    @property
    def different(self) -> list[TriedOrder]:
        return [r for r in super().different if r.unreached is None]

    def __str__(self) -> str:
        return "\n".join([str(self.race), f"{len(self.runs)} orders; {self._differ()}", *map(str, self.runs)])

    def __repr__(self) -> str:
        return f"<{len(self.runs)} orders of {self.race.name}, {len(self.different)} differ>"


PAST, FAR = "past the other access", "until they all wait"


def try_race(world: World, race: Union[Race, LostUpdate], outcome: Callable[[World], object], max_steps: int) -> TriedRace:
    from ._world import LostUpdate
    baseline = came_to(lambda: outcome(world.copy()))
    if isinstance(race, LostUpdate):
        load, store = race.load, race.store
        place = f"between its load at {load.location} and its store at {store.location}"
        orders = [(load, place, race.other, how) for how in (PAST, FAR)]
        held_after = store
    else:
        # The run did `first` before `second`. The other way round needs `first` held. `second` held longer than it was lets what
        # comes after `first` happen before it, too.
        orders = [(a, f"before its {a.op} at {a.location}", b, how)
                  for a, b, how in ((race.first, race.second, PAST), (race.first, race.second, FAR), (race.second, race.first, FAR))]
        held_after = None
    runs = []
    for held, place, other, how in orders:
        copy, unreached = _brought_about(world, race.name, held, held_after, other, how, max_steps)
        runs.append(TriedOrder(held.name or "/".join(map(str, held.thread)), place, how,
                               None if unreached else came_to(lambda: outcome(copy)), unreached))
    return TriedRace(race, baseline, runs)


def _brought_about(world: World, name: str, held: Access, store: Optional[Access], other: Access, how: str,
                   max_steps: int) -> tuple[World, Optional[str]]:
    """A copy in which the one thread was held at its access, before `held`, or between `held` and its `store`, while the others
    went on; or why there is none."""
    copy = world.copy()
    before = held.step - 1 - copy._native.steps_done()
    if before < 0:
        return copy, "the world is already past the access; take a copy before the run that you watch, and pass that"
    if before:
        # Up to here it is the run in which the race was seen, step for step, if that was a plain one.
        copy.run(max_steps=before)
    thread = Thread(copy, held.thread)
    if not _is_about_to(thread, name, held.op):
        return copy, "the thread is elsewhere at this step; the run that you watched wasn't a plain `run()` from this world"
    if store is None:
        return copy, _others_go(copy, thread, name, other, how, max_steps)
    # Between the load and the store the thread may still have the lock of the one, or already that of the other. It is held
    # after the load, or else after the first lock that it gives back with which the other gets past.
    thread.step()
    first: Optional[str] = None
    while True:
        here = copy.copy()
        unreached = _others_go(here, Thread(here, held.thread), name, other, PAST, max_steps)
        if not unreached:
            if how == FAR:
                unreached = _others_go(copy, thread, name, other, FAR, max_steps)
                return copy, unreached
            return here, None
        first = first or unreached
        if not _gives_a_lock_back(thread, name, store):
            return copy, first


def _gives_a_lock_back(thread: Thread, name: str, store: Access) -> bool:
    """Moves the thread on to right after the next lock that it gives back, unless its store comes first."""
    for _ in range(MOST_BETWEEN):
        if thread.is_gone or not thread.can_go or _is_about_to(thread, name, store.op):
            return False
        step = thread.next_step
        thread.step()
        if step.startswith("unlock ") or step.startswith("store ") and "Sync" in step and ".state = 0" in step:
            return True
    return False


#: So many steps of a thread between its load and its store are looked at.
MOST_BETWEEN = 100_000


def _others_go(world: World, thread: Thread, name: str, other: Access, how: str, max_steps: int) -> Optional[str]:
    """The others go on while the thread is held. Returns why they can't, if so."""
    if how == FAR:
        # Not on into the time: a program with a timer would never come to an end.
        ended = world.run(hold=[thread, "time"], max_steps=max_steps)
        if ended.reason == "limit":
            return f"the others still ran after {max_steps} steps"
        return None if ended.steps else "nothing else can go on while it is held"
    passing, who = Thread(world, other.thread), other.name or "the other thread"
    ended = world.run(until={passing: other.location.split(" from ")[0]}, hold=[thread], max_steps=max_steps)
    if ended.thread is None:
        return f"{who} doesn't come to {other.location}: {'; '.join(ended.diagnostics) or f'the run ended as {ended.reason}'}"
    # To the access itself, and past it.
    for _ in range(1000):
        if passing.is_gone or not passing.can_go:
            break
        done = _is_about_to(passing, name, other.op)
        passing.step()
        if done:
            return None
    return f"{who} came to {other.location} and does not access {name} there"


def _is_about_to(thread: Thread, name: str, op: str) -> bool:
    if thread.is_gone:
        return False
    # A step says `store shop.Till@449696.left = 1`. A class of another loader than the program's has that in the race's name only.
    step, access = _LOADER.sub("", thread.next_step), f"{op} {_LOADER.sub('', name)}"
    return step == access or step.startswith((f"{access} ", f"{access},"))


_LOADER = re.compile(r" of loader \d+")
