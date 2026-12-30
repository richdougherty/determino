"""Monitors, heap and clocks of a world, as data."""

from __future__ import annotations

from typing import TYPE_CHECKING, NamedTuple, Optional

if TYPE_CHECKING:
    from ._process import Process
    from ._thread import Thread


class MonitorState(NamedTuple):
    """A monitor that is owned, contended or waited on: one entry of `World.monitors`.

    process: the process whose object it is.
    object: the object, such as `java.lang.Object@4711`.
    owner: the platform thread that owns it, or `None`.
    virtual_owner: the virtual thread that owns it, such as `java.lang.VirtualThread@4711`, or `None`. Only a JVM whose virtual threads
        can unmount in a monitor has these; elsewhere the carrier is the owner.
    entry_count: how many times the owner has entered it.
    blocked: threads that are blocked entering it.
    waiting: threads in `Object.wait`, the longest waiting first."""

    process: Process
    object: str
    owner: Optional[Thread]
    virtual_owner: Optional[str]
    entry_count: int
    blocked: list[Thread]
    waiting: list[Thread]

    def __str__(self) -> str:
        owner = self.owner or self.virtual_owner
        said = [f"owned by {owner}" + (f" (entry count {self.entry_count})" if self.entry_count > 1 else "") if owner else "not owned"]
        said += [f"{what}: {', '.join(map(str, of))}" for what, of in (("blocked", self.blocked), ("waiting", self.waiting)) if of]
        return f"{self.object}: {'; '.join(said)}"


class HeapUsage(NamedTuple):
    """The heap of a JVM: `Process.heap_usage`.

    used: bytes in use.
    peak: the highest value of `used` so far.
    limit: the maximum heap size in bytes, or `None` if no limit was set.
    allocation_stats: for each class, the number of objects allocated since the start and their bytes, including objects that were collected."""

    used: int
    peak: int
    limit: Optional[int]
    allocation_stats: dict[str, tuple[int, int]]


class ClockState(NamedTuple):
    """The clocks of a machine: `Machine.clock`.

    cycles: processor cycles since boot.
    hertz: the processor's frequency.
    cycles_per_step: how many cycles one step takes.
    monotonic: seconds on the monotonic clock, which `System.nanoTime` reads.
    wall_clock: seconds since 1970 on the wall clock, which `System.currentTimeMillis` reads."""

    cycles: int
    hertz: int
    cycles_per_step: int
    monotonic: float
    wall_clock: float
