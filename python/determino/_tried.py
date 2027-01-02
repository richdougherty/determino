"""What becomes of a data race or a possible lost update when its threads take turns in another order: `World.try_race`."""
from __future__ import annotations

import re
from typing import TYPE_CHECKING, Callable, Iterator, NamedTuple, Optional, Union

from ._compared import Compared, came_to
from ._thread import Thread

if TYPE_CHECKING:
    from ._world import Access, LostUpdate, Race, World


class TriedOrder(NamedTuple):
    """A run in which a thread was held right before one of its accesses, while others went on.

    thread: the name of the thread that was held.
    place: where it was held: `before its store at shop.Till.pay:15`, for a lost update `between its load at ... and its store
        at ...`, and for a long or a double on a 32-bit machine also `between the two halves of its store at ...`. On ARM and POWER also
        `defers its store at ...`: no thread is held, but the processor does the store after what follows it; and
        `loads a stale value (1 store older) at ...`: the load returns what was there before the store.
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
        held = "" if self.place.startswith(("defers", "loads")) else "held "
        end = f"not reached: {self.unreached}" if self.unreached else repr(self.outcome)
        return f"{self.thread} {held}{self.place}, the others go {self.others}: {end}"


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


def try_race(world: World, race: Union[Race, LostUpdate], outcome: Callable[[World], object], max_steps: Optional[int]) -> TriedRace:
    from ._world import LostUpdate
    if not isinstance(race, LostUpdate) and race.first.op == "call":
        raise ValueError("try_race takes races of fields and lost updates, not calls: try the entries of world.lost_updates(), or "
                         "world.each_delayed_hit with a line within " + race.name.split("@")[0].removesuffix("()"))
    quiet = world.copy()
    quiet.detect_races(False)
    baseline = came_to(lambda: outcome(quiet))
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
    runs, accesses = [], _Accesses(world, race.name)
    for held, place, other, how in orders:
        copy, unreached = _brought_about(accesses, held, held_after, other, how, max_steps)
        runs.append(TriedOrder(held.name or "/".join(map(str, held.thread)), place, how,
                               None if unreached else came_to(lambda: outcome(copy)), unreached))
    if not isinstance(race, LostUpdate):
        first = race.first
        for copy, unreached, place in _of_the_processor(accesses, first, race.second, max_steps):
            runs.append(TriedOrder(first.name or "/".join(map(str, first.thread)), f"{place} at {first.location}", PAST,
                                   None if unreached else came_to(lambda: outcome(copy)), unreached))
        for copy, unreached, place in _older_values(accesses, first, race.second):
            runs.append(TriedOrder(race.second.name or "/".join(map(str, race.second.thread)), f"{place} at {race.second.location}",
                                   PAST, None if unreached else came_to(lambda: outcome(copy)), unreached))
    return TriedRace(race, baseline, runs)


def _of_the_processor(accesses: _Accesses, held: Access, other: Access,
                      max_steps: Optional[int]) -> Iterator[tuple[World, Optional[str], str]]:
    """What only some machines do: a half of a long is seen on 32 bits, and ARM and POWER do a store after what follows it."""
    name = accesses.name
    copy, thread, unreached = accesses.before(held)
    if unreached:
        return
    torn = copy.copy()
    its = Thread(torn, held.thread)
    its.step()
    # On x86 the half waits in the store buffer, behind the stores before it.
    while f"drain {its._step_id}" in torn.possible_steps():
        torn.step(f"drain {its._step_id}")
    if _is_about_to(its, f"{name}+4", held.op):
        yield torn, _others_go(torn, its, name, other, PAST, max_steps), f"between the two halves of its {held.op}"
    if held.op != "store" or f"later {thread._step_id}" not in copy.possible_steps():
        return
    thread.defer()
    # The others see the store missing for as long as nothing forces it out, so the thread stops right before that. If it then has a
    # lock that the others need, they go on together with it.
    far = _as_far_as_it_is_late(copy, thread)
    unreached = _others_go(far, Thread(far, held.thread), name, other, PAST, max_steps)
    if unreached:
        forced = f"the processor does the store at the latest before {_next_shown(Thread(far, held.thread))}, and until then {unreached}"
        together = _others_go(copy, None, name, other, PAST, max_steps)
        if not together and _is_late(copy, thread):
            far, unreached = copy, None
        else:
            unreached = forced
    yield far, unreached, "defers its store"


def _older_values(accesses: _Accesses, store: Access, load: Access) -> Iterator[tuple[World, Optional[str], str]]:
    """The other side of what ARM and POWER do: the load, which came after the store, gives a value from before it, though its thread
    may have seen what the other thread stored later."""
    if (store.op, load.op) != ("store", "load"):
        return
    copy, thread, unreached = accesses.before(load)
    if unreached:
        return
    older = f"older {thread._step_id}/"
    ways = [int(s.removeprefix(older)) for s in copy.possible_steps() if s.startswith(older)]
    if not ways and f"later {thread._step_id}" in copy.possible_steps():
        # Once a thread has seen what was stored later and then does a fence, its loads give nothing older.
        fence = _last_fence(copy, accesses.name, load, store)
        yield copy, (f"the thread observed a newer value before its {fence}, which orders its later loads" if fence else
                     "no older value is available to it"), "loads a stale value"
    # The nearest one, and the one furthest back: a field that is stored in a loop has many.
    for back in sorted({min(ways), max(ways)} if ways else ()):
        far = copy.copy()
        Thread(far, load.thread).load_older(back)
        yield far, None, f"loads a stale value ({back} {'stores' if back > 1 else 'store'} older)"


def _last_fence(world: World, name: str, load: Access, store: Access) -> Optional[str]:
    """The thread's last step between the store and its load that keeps its loads in order, if it is near the load."""
    if not world.history:
        return None
    back = min(NEAR, load.step - 1 - store.step)
    start = world.copy()
    start.reverse_steps(back)

    def fence_before_the_load(step: Callable[[World, Thread], object], steps: int) -> tuple[bool, Optional[str]]:
        copy, fence, reached, found = start.copy(), None, False, None
        thread = Thread(copy, load.thread)
        for _ in range(steps):
            if not thread.is_gone and _is_about_to(thread, name, "load"):
                reached, found = True, fence
            if thread.is_gone or not thread.can_go and step is alone:
                break
            if thread.next_step.split(" ")[0] in ORDER:
                fence = _next_shown(thread)
            step(copy, thread)
        return reached, found

    def alone(copy: World, thread: Thread) -> None:
        thread.step()
    # The threads mostly ran one after the other, so these are the thread's own steps. If not, the history has them all, but going
    # along it step by step takes long.
    reached, found = fence_before_the_load(alone, back + 1)
    if not reached and back <= MOST_REPLAYED:
        _, found = fence_before_the_load(lambda copy, thread: copy.replay_steps(1), back + 1)
    return found


def _next_shown(thread: Thread) -> str:
    """What a thread does next and where, such as `store Till.open = 1 at shop.Till.open:12`."""
    if thread.is_gone:
        return "its end"
    calls = [c for c in thread.calls if c.line is not None]
    of_the_jdk = ("java.", "jdk.", "sun.")
    shown = [f"{c.class_name}.{c.method}:{c.line}" for c in calls]
    own = next((at for at in shown if not at.startswith(of_the_jdk)), None)
    at = f" at {shown[0]}" if shown else ""
    return f"{thread.next_step}{at}" + (f" from {own}" if own and own != shown[0] else "")


def _is_late(world: World, thread: Thread) -> bool:
    return any(s.startswith(f"late {thread._step_id}/") for s in world.possible_steps())


def _as_far_as_it_is_late(world: World, thread: Thread) -> World:
    """A copy in which the thread went on by itself, to right before the step that forces its deferred store out."""
    def after(steps: int) -> World:
        copy = world.copy()
        copy.run(only=[Thread(copy, thread.who)], max_steps=steps)
        return copy
    low, high = 0, 1
    while high < MOST_BETWEEN and _is_late(after(high), thread):
        low, high = high, high * 2
    while high - low > 1:
        middle = (low + high) // 2
        low, high = (middle, high) if _is_late(after(middle), thread) else (low, middle)
    return after(low) if low else world.copy()


def _brought_about(accesses: _Accesses, held: Access, store: Optional[Access], other: Access, how: str,
                   max_steps: Optional[int]) -> tuple[World, Optional[str]]:
    """A copy in which the one thread was held at its access, before `held`, or between `held` and its `store`, while the others
    went on; or why there is none."""
    name = accesses.name
    copy, thread, unreached = accesses.before(held)
    if unreached:
        return copy, unreached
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


class _Accesses:
    """Copies of a world in which a thread stands right before one of its accesses. To go back in a long history takes longer than
    to run on from there, so it is done once for each access."""

    def __init__(self, world: World, name: str):
        self.world, self.name = world, name
        self._at: dict[int, tuple[World, Optional[str]]] = {}

    def before(self, held: Access) -> tuple[World, Thread, Optional[str]]:
        """A copy; or why there is none."""
        if held.step not in self._at:
            world, _, unreached = _to_the_access(self.world, self.name, held)
            self._at[held.step] = world, unreached
        world, unreached = self._at[held.step]
        copy = world.copy()
        return copy, Thread(copy, held.thread), unreached


def _to_the_access(world: World, name: str, held: Access) -> tuple[World, Thread, Optional[str]]:
    copy = world.copy()
    # Nobody asks the copy for its races. With the notes for them it would take several times as long, and gigabytes.
    copy.detect_races(False)
    thread = Thread(copy, held.thread)
    before = held.step - 1 - copy._native.steps_done()
    if before < 0:
        if not copy.history:
            return copy, thread, ("the world is already past the access; take a copy before the run that you watch, and pass that, "
                                  "or set world.history = True before that run")
        copy.reverse_steps(-before)
        if copy._native.steps_done() != held.step - 1:
            return copy, thread, "the access was before world.history was turned on"
    elif before:
        # Up to here it is the run in which the race was seen, step for step, if that was a plain one.
        copy.run(max_steps=before)
    if not _is_about_to(thread, name, held.op):
        return copy, thread, ("the thread is elsewhere at this step; the run that you watched wasn't a plain `run()` from this world; "
                              "set world.history = True before it and call try_race on the world that ran")
    return copy, thread, None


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


#: The steps that keep a thread's later loads in order.
ORDER = ("fence", "loadfence", "lock", "try")

#: So many steps before a load are looked at for what keeps the load in order.
NEAR = 3000
MOST_REPLAYED = 300

#: So many steps of a thread between its load and its store are looked at.
MOST_BETWEEN = 100_000


def _others_go(world: World, thread: Optional[Thread], name: str, other: Access, how: str, max_steps: Optional[int]) -> Optional[str]:
    """The others go on while the thread is held. Returns why they can't, if so."""
    if how == FAR:
        # Not on into the time: a program with a timer would never come to an end.
        ended = world.run(hold=[thread, "time"], max_steps=max_steps)
        if ended.reason == "limit":
            return f"the others still ran after {max_steps} steps"
        return None if ended.steps else "nothing else can go on while it is held"
    passing, who = Thread(world, other.thread), other.name or "the other thread"
    ended = world.run(until={passing: other.location.split(" from ")[0]}, hold=[thread] if thread else [], max_steps=max_steps)
    if ended.thread is None:
        return f"{who} doesn't come to {other.location}: {'; '.join(ended.diagnostics) or f'the run ended as {ended.reason}'}"
    return _passes(passing, name, other)


def _passes(passing: Thread, name: str, other: Access) -> Optional[str]:
    """The thread, which stands at the line, goes to the access itself and past it."""
    for _ in range(1000):
        if passing.is_gone or not passing.can_go:
            break
        done = _is_about_to(passing, name, other.op)
        passing.step()
        if done:
            if _is_about_to(passing, f"{name}+4", other.op):
                passing.step()
            return None
    return f"{other.name or 'the other thread'} reached {other.location} without accessing {name}"


def _is_about_to(thread: Thread, name: str, op: str) -> bool:
    if thread.is_gone:
        return False
    # A step says `store shop.Till@449696.left = 1`. A class of another loader than the program's has that in the race's name only.
    step, access = _LOADER.sub("", thread.next_step), f"{op} {_LOADER.sub('', name)}"
    return step == access or step.startswith((f"{access} ", f"{access},"))


_LOADER = re.compile(r" of loader \d+")
