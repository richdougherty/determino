"""Who chooses what comes next in a run where the script doesn't."""

from __future__ import annotations

from collections.abc import Mapping
from typing import Optional, Union

from . import _determino

__all__ = ["Policy"]


class Policy:
    """What a run does wherever the script leaves a choice: which thread goes next and for how long, when stores reach memory, when
    network data arrives, and so on. Each part can be set by itself; the first value named below is its default, which `"default"` also selects:

        world.run(policy=determino.Policy(quantum=100, network="delayed"))
        world.policy = determino.Policy.chaos(7, threads="round-robin")  # for all runs of this world

    threads: `"round-robin"`, the first thread that can run, then the next, and so on; `"random"`, a random order with a fixed
        quantum; `"random-priority"`, random priorities, where the runnable thread with the highest one runs, including
        immediately when another thread wakes it, and at random points, a `quantum` apart on average, the running thread drops to
        the lowest priority; or
        `"random-quantum"`, a random order with quanta of random length, which can starve a thread for long stretches.
    quantum: maximum steps a thread runs before the next one is chosen. None: until it blocks. A thread that busy-waits never
        blocks, so such a run ends only by `until` or `max_steps`. Unused with `threads="random-quantum"`.
    priorities: a dict from thread names to numbers. The runnable thread with the highest priority runs first; `threads`
        breaks ties. A name can be a pattern such as `"pool-*"`; the first match counts. All other threads have 0.
    memory: when pending stores and loads complete: `"per-round"`, after each thread has had a turn, or `"random"`, at random times.
    network: when sent data arrives: `"immediate"`, stream data at once and datagrams once nothing else can happen; `"delayed"`,
        all data once nothing else can happen; or `"random"`, delayed, in pieces, and datagrams out of order. A thread that polls in
        vain gets what is in transit.
    disk: when the disk writes what isn't synced: `"on-idle"`, once nothing else can happen, or `"random"`, at random times.
    transfers: `"full"`, or `"partial"`: some reads and writes transfer fewer bytes than asked for.
    wakeups: `"normal"`, or `"spurious"`: `park` and `Object.wait` sometimes return without a reason.
    time: `"on-idle"`, time passes only once nothing else can happen; `"random"`, pauses between turns, and late timers.
    gc: `"on-demand"`, when the program or a script asks or the heap is full; `"random"`, also at random points, in a JVM with
        `gc=True`.
    seed: selects the random choices. The same seed on the same world gives the same run.

    `str()` gives the policy as text, such as `quantum=100 network=delayed`. The debugger's `policy` command and `determino-java
    --policy` take that form, and so does `Policy.parse`."""

    __slots__ = ("_words",)
    _words: str

    def __init__(self, *, threads: str = "round-robin", quantum: Optional[int] = 10_000, priorities: Optional[Mapping[str, int]] = None,
                 memory: str = "per-round", network: str = "immediate", disk: str = "on-idle", transfers: str = "full",
                 wakeups: str = "normal", time: str = "on-idle", gc: str = "on-demand", seed: int = 0) -> None:
        words = {"threads": threads, "quantum": "none" if quantum is None else quantum, "memory": memory, "network": network,
                 "disk": disk, "transfers": transfers, "wakeups": wakeups, "time": time, "gc": gc, "seed": seed}
        self._words = _determino.policy([(name, str(value)) for name, value in words.items()], list((priorities or {}).items()))

    @staticmethod
    def chaos(seed: int, **parts: object) -> Policy:
        """Each part at its last value above, as with `world.run(chaos=seed)`, except those given: `Policy.chaos(7, network="immediate")`. It makes
        only legal choices and causes no faults."""
        named = {name: value for name, value in parts.items() if name != "priorities"}
        words = [("chaos", str(seed)), *((name, "none" if value is None else str(value)) for name, value in named.items())]
        priorities = parts.get("priorities") or {}
        assert isinstance(priorities, Mapping)
        return Policy._of(_determino.policy(words, list(priorities.items())))

    @staticmethod
    def parse(text: str) -> Policy:
        """The policy that `str()` gave this text for. Parts that aren't in it are the default's."""
        words = [word.partition("=") for word in text.split()]
        return Policy._of(_determino.policy([(name, value) for name, _, value in words], []))

    @staticmethod
    def _of(words: str) -> Policy:
        policy = object.__new__(Policy)
        policy._words = words
        return policy

    def __str__(self) -> str:
        return self._words

    def __repr__(self) -> str:
        return f"<policy {self._words or 'default'}>"

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Policy) and self._words == other._words

    def __hash__(self) -> int:
        return hash(self._words)


def policy_words(policy: Union[Policy, str, None], chaos: Optional[int]) -> Optional[str]:
    """The text of what a run was given. None: the world's own."""
    if policy is not None and chaos is not None:
        raise ValueError("specify either policy or chaos; Policy.chaos(SEED, ...) changes single parts of chaos")
    if chaos is not None:
        return str(Policy.chaos(chaos))
    return None if policy is None else str(Policy.parse(policy) if isinstance(policy, str) else policy)
