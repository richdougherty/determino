"""Where a program's steps went."""

from __future__ import annotations

from typing import Callable, Iterable, NamedTuple, Optional

from ._determino import Profile as _NativeProfile


class Steps(NamedTuple):
    """Steps of one kind performed by a thread in the same call stack, outermost frame first."""
    thread: str
    kind: str
    calls: tuple[str, ...]
    steps: int


class Profile:
    """Profile of where a program's steps went, created by `World.profile` or `World.history_profile`. Printed, it shows a table of the methods with the
    most steps. A step is not time: code taking many steps here may run quickly on a real JVM whose compiler optimizes much
    of it out."""

    def __init__(self, every: int = 1009, _native: Optional[_NativeProfile] = None):
        self._native = _native or _NativeProfile(every)

    @property
    def samples(self) -> list[Steps]:
        """All sampled step groups, most steps first. Kinds: "own", "load", "store", "swap", "fence", "lock", and "system"."""
        return [Steps(thread, kind, tuple(calls), steps) for thread, kind, calls, steps in self._native.steps()]

    @property
    def steps(self) -> int:
        """Estimated total step count based on the sampled steps."""
        return sum(s.steps for s in self.samples)

    def by(self, what: str = "self") -> dict[str, int]:
        """Aggregates steps by a key, most first: "self" (the steps of each method itself), "total" (with everything it called),
        "thread", or "kind"."""
        keys: dict[str, Callable[[Steps], Iterable[str]]] = {
            "self": lambda s: s.calls[-1:], "total": lambda s: set(s.calls),
            "thread": lambda s: [s.thread], "kind": lambda s: [s.kind],
        }
        if what not in keys:
            raise ValueError(f"{what!r} is not one of {', '.join(keys)}")
        totals: dict[str, int] = {}
        for s in self.samples:
            for name in keys[what](s):
                totals[name] = totals.get(name, 0) + s.steps
        return dict(sorted(totals.items(), key=lambda i: (-i[1], i[0])))

    def save(self, path: str) -> None:
        """Saves the profile to a file for flame graph tools, with one line per stack: `thread;outer;inner steps`."""
        totals: dict[str, int] = {}
        for s in self.samples:
            line = ";".join(name.replace(";", ",") for name in (s.thread, *s.calls))
            totals[line] = totals.get(line, 0) + s.steps
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.writelines(f"{line} {steps}\n" for line, steps in sorted(totals.items()))

    def __str__(self) -> str:
        total, own, total_of = self.steps, self.by("self"), self.by("total")
        if not total:
            return "no steps"

        def share(steps: int) -> str:
            return f"{100 * steps / total:5.1f}%"

        lines = [f"{total:,} steps: " + ", ".join(f"{share(n).strip()} {kind}" for kind, n in self.by("kind").items()),
                 "    self   total  method"]
        lines += [f"  {share(n)}  {share(total_of[name])}  {name}" for name, n in list(own.items())[:25]]
        return "\n".join(lines)
