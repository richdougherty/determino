"""What orders two accesses: `World.happens_before`."""
from __future__ import annotations

from typing import TYPE_CHECKING, NamedTuple, Optional

if TYPE_CHECKING:
    from ._world import Access, World


class HappensBeforeStep(NamedTuple):
    """One step that orders two threads: one entry of `HappensBeforeChain.steps`.

    thread: the thread, as (machine, process, thread).
    name: the thread's name.
    event: the step, such as `unlock shop.Till@449608` or `store shop.Till.open = 1`.
    location: where the thread stood, as in `Access`.
    step: the world's step count at that step."""

    thread: tuple[int, int, int]
    name: str
    event: str
    location: str
    step: int

    def __str__(self) -> str:
        return f"{self.step}  {self.name}  {self.event}  at {self.location}"


class HappensBeforeChain:
    """What puts one access after another: the result of `World.happens_before`.

    first, second: the two accesses (`Access`), in the order in which the run did them.
    steps: a list of `HappensBeforeStep`: how the second thread came after the first access. Each pair of a release
        and an acquire, such as an unlock and the next lock of the same monitor, passes the order on to one more thread.
        Empty if one thread did both.

    `print` shows the first access, the steps, and the second access."""

    def __init__(self, first: Access, second: Access, steps: list[HappensBeforeStep]):
        self.first, self.second, self.steps = first, second, steps

    def __str__(self) -> str:
        def shown(a: Access) -> str:
            return f"{a.step}  {a.name}  {a.op}  at {a.location}"
        return "\n".join([shown(self.first), *(f"  {s}" for s in self.steps), shown(self.second)])

    def __repr__(self) -> str:
        return f"<ordered by {len(self.steps)} steps>"


def happens_before(world: World, first: Access, second: Access) -> Optional[HappensBeforeChain]:
    if "call" in (first.op, second.op):
        raise ValueError("happens_before takes accesses, not calls: world.races() lists two calls only if nothing orders them")
    if second.step < first.step:
        first, second = second, first
    found = world._native.happens_before((first.thread, first.step), (second.thread, second.step))
    return None if found is None else HappensBeforeChain(first, second, [HappensBeforeStep(*s) for s in found])
