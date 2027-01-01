"""The history of a world, replayed in parts."""

from __future__ import annotations

from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from . import _determino
    from ._world import World


class Analysis:
    """A replay in parts of a world's history, which records races, stale loads, or accesses: `World.analyze` starts one."""

    def __init__(self, native: _determino.Analysis):
        self._native = native
        self._world: World | None = None

    def __repr__(self) -> str:
        return f"<Analysis {self.steps:,} of {self.total_steps:,} steps>"

    def advance(self, steps: int = 2**63) -> bool:
        """Replays about this many more steps, up to a point where every thread has had its turn. Returns True once the replay is
        complete. Without an argument it replays the rest."""
        if steps < 1:
            raise ValueError("steps must be positive")
        self._world = None
        return self._native.advance(steps)

    @property
    def steps(self) -> int:
        """The number of steps replayed so far."""
        return self._native.progress()[0]

    @property
    def total_steps(self) -> int:
        """The number of steps in the history."""
        return self._native.progress()[1]

    @property
    def is_done(self) -> bool:
        return self.steps == self.total_steps

    @property
    def world(self) -> World:
        """A world at the point that the replay has reached, without a history. Its `races`, `potential_races`, `lost_updates`,
        `stale_loads`, `leaked_files`, `lock_order_inversions`, `missed_notifications`, `unsynced_outputs`, and `access_log` (with the same places) return what the replay has recorded."""
        if self._world is None:
            from ._world import World
            self._world = World()
            self._world._native = self._native.world()
            self._world._is_analyzed = True
        return self._world
