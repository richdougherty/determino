"""Runs that differ from one another in one fault, and what each came to."""
from __future__ import annotations

from typing import Callable, Generic, Optional, Protocol, TypeVar

from ._errors import NotModelled


class Run(Protocol):
    @property
    def outcome(self) -> object: ...


R = TypeVar("R", bound=Run)


class Compared(Generic[R]):
    """An outcome without a fault, and one for each fault."""

    def __init__(self, baseline: object, runs: list[R]):
        self.baseline, self.runs = baseline, runs

    @property
    def different(self) -> list[R]:
        return [r for r in self.runs if r.outcome != self.baseline]

    def _differ(self) -> str:
        n = len(self.different)
        return f"{n} differ{'s' * (n == 1)} from the baseline {self.baseline!r}"


class HitRuns(Compared[R]):
    """An outcome without a change, and one for each time that a point was reached.

    cut: whether the point was reached more often than `most`, so that later times were not tried.
    unreached: why the point was not reached at all, as far as it is known; None if it was."""

    def __init__(self, baseline: object, runs: list[R], cut: bool, unreached: Optional[str]):
        super().__init__(baseline, runs)
        self.cut, self.unreached = cut, unreached

    def _shown(self, change: str) -> list[str]:
        """The lines of `print`: how many runs with such a change, and the different ones."""
        end = ", and the point was reached more often than was tried (most)" if self.cut else ""
        end += "" if self.unreached is None else f"; {self.unreached}"
        first = f"{len(self.runs)} run{'s' * (len(self.runs) != 1)} with {change}, {self._differ()}{end}"
        return [first, *(f"  {run}" for run in self.different)]


def came_to(run: Callable[[], object]) -> object:
    """What a run with a fault returns, or its exception in words: a failed assertion is an outcome too."""
    try:
        return run()
    except NotModelled:
        raise
    except Exception as e:
        return f"{type(e).__name__}: {e}"
