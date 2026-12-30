"""One run for each place where the data of a write can be divided into two TCP segments: `File.each_split`."""
from __future__ import annotations

from itertools import combinations
from typing import TYPE_CHECKING, Callable, Iterable, NamedTuple, Optional, Union

from ._compared import Compared, came_to

if TYPE_CHECKING:
    from ._world import World


class Split(NamedTuple):
    """A run in which the data arrived in parts, and its outcome.

    at: where it was cut, as offsets in bytes.
    outcome: what the program did."""

    at: tuple[int, ...]
    outcome: object


class Splits(Compared[Split]):
    """The results of `File.each_split` or `Connection.each_split`.

    baseline: the outcome with the data in one piece.
    data: the data.
    runs: a `Split` for each way to divide it, each in a run of its own. The last one has every byte by itself.
    different: those of `runs` whose outcome differs from the baseline.

    `print` shows the baseline, the number of runs, and the outcomes that differ with the offsets that lead to each."""

    def __init__(self, baseline: object, data: bytes, runs: list[Split], truncate: bool):
        super().__init__(baseline, runs)
        self.data, self._truncate = data, truncate

    def __str__(self) -> str:
        what = "truncated" if self._truncate else "split"
        lines = [f"{what} {len(self.data)} bytes in {len(self.runs)} ways, one per run; {self._differ()}"]
        grouped: dict[str, list[Split]] = {}
        for run in self.different:
            grouped.setdefault(repr(run.outcome), []).append(run)
        for outcome, runs in grouped.items():
            shown = ", ".join(self._where(run.at) for run in runs[:8])
            lines.append(f"at {shown}{f' and {len(runs) - 8} more' if runs[8:] else ''}: {outcome}")
        first = self.different[0].at if self.different else ()
        if len(first) == 1:
            before, after = self.data[:first[0]], self.data[first[0]:]
            lines.append(f"first: {'...' if before[20:] else ''}{before[-20:]!r} | {after[:20]!r}{'...' if after[20:] else ''}")
        return "\n".join(lines)

    def _where(self, at: tuple[int, ...]) -> str:
        if len(at) > 1 and len(at) == len(self.data) - 1:
            return "every byte"
        return "+".join(map(str, at))

    def __repr__(self) -> str:
        return f"<{len(self.runs)} splits, {len(self.different)} differ>"


def each_split(world: World, write: Callable[[World, bytes], object], close: Callable[[World], object], data: Union[bytes, str],
               outcome: Callable[[World], object], cuts: int, at: Optional[Iterable[int]], truncate: bool) -> Splits:
    data = data.encode() if isinstance(data, str) else bytes(data)
    if cuts < 1:
        raise ValueError(f"cuts={cuts}: at least 1")
    places = sorted(set(range(1, len(data)) if at is None else at))
    if places and not 0 < places[0] <= places[-1] < len(data):
        raise ValueError(f"at: offsets from 1 to {len(data) - 1}")

    def run(cut: tuple[int, ...]) -> object:
        copy = world.copy()
        for start, end in zip((0, *cut), (*cut, len(data))):
            if start:
                # Each part is read before the next is sent.
                copy.run(hold=["time"])
                if truncate:
                    close(copy)
                    break
            write(copy, data[start:end])
        return outcome(copy)

    ways = [cut for n in range(1, 2 if truncate else cuts + 1) for cut in combinations(places, n)]
    # With two bytes, or three and two cuts, this is one of them already.
    if not truncate and at is None and tuple(places) not in ways and places:
        ways.append(tuple(places))
    return Splits(run(()), data, [Split(cut, came_to(lambda: run(cut))) for cut in ways], truncate)
