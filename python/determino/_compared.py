"""Runs that differ from one another in one fault, and what each came to."""
from __future__ import annotations

from typing import Callable, Generic, Protocol, TypeVar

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


def came_to(run: Callable[[], object]) -> object:
    """What a run with a fault returns, or its exception in words: a failed assertion is an outcome too."""
    try:
        return run()
    except NotModelled:
        raise
    except Exception as e:
        return f"{type(e).__name__}: {e}"
