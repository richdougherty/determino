"""One run for each call that changes a file, in which that one fails, and one for each state that a power cut can leave:
`World.each_failed_syscall` and `Machine.each_power_cut`."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any, Callable, NamedTuple, Optional

from ._compared import Compared, came_to
from ._points import changes_file, points_by_thread
from ._thread import Thread

if TYPE_CHECKING:
    from ._machine import Machine
    from ._world import World


class FileSyscall(NamedTuple):
    """A system call of a program that changes a file or whether it is safe on disk.

    number: its place among the calls of the run, from 1.
    thread: the thread that makes it.
    call: `write`, `sync`, `resize`, `create`, `empty` (a file that is opened to be written anew), `rename`, `remove`, `link`,
        `make link`, `clone`, or `make directory`.
    path: the file. One without a name any more is `(deleted)`.
    to: the other path of a `rename`, a link, or a `clone`.
    size: how many bytes a `write` has, or how long a `resize` makes the file.
    location: where the thread stands in the innermost method that is not the JDK's, such as `shop.Store.save:15`, if anywhere.
    errors: the errors that this call commonly returns, and `disk_full` if it needs room on the disk."""

    number: int
    thread: Thread
    call: str
    path: str
    to: Optional[str]
    size: int
    location: Optional[str]
    errors: list[str]

    def __str__(self) -> str:
        size = f" {self.size} bytes" if self.call in ("write", "resize") else ""
        to = f" to {self.to}" if self.to else ""
        return f"call {self.number}, {self.call}{size} {self.path}{to}{f' at {self.location}' if self.location else ''}"

    def _same(self) -> tuple[object, ...]:
        """What the same call of another copy of the world has in common with it."""
        return (self.thread.who, *self[2:])


def told(world: World, number: int, call: tuple[Any, ...]) -> FileSyscall:
    """The call as the native part tells of it."""
    who, *rest = call
    return FileSyscall(number, Thread(world, who), *rest)


class FailedSyscall(NamedTuple):
    """A run in which one call failed, and its outcome."""

    call: FileSyscall
    outcome: object


class FailedSyscalls(Compared[FailedSyscall]):
    """The results of `World.each_failed_syscall`.

    baseline: the outcome with no call failing.
    calls: the calls of that run that change files, in order.
    runs: a `FailedSyscall` for each call that failed, each in a run of its own.
    different: those of `runs` whose outcome differs from the baseline.

    `print` shows the baseline, the number of runs, and each run that differs."""

    def __init__(self, baseline: object, calls: list[FileSyscall], runs: list[FailedSyscall], error: str):
        super().__init__(baseline, runs)
        self.calls, self._error = calls, error

    def __str__(self) -> str:
        how = "the disk full from the call on" if self._error == "disk_full" else self._error
        head = f"failed {len(self.runs)} of {len(self.calls)} calls that change files, one per run, with {how}; {self._differ()}"
        return "\n".join([head, *(f"{r.call}: {r.outcome!r}" for r in self.different)])

    def __repr__(self) -> str:
        return f"<{len(self.runs)} failed calls, {len(self.different)} differ>"


class FileWatch:
    """The calls that change files in the runs of a world, and which one fails, with what."""

    def __init__(self, world: World, number: int, error: str):
        self.world, self.number, self.error = world, number, error
        self.calls: list[FileSyscall] = []

    def copy(self, world: World) -> FileWatch:
        """For a copy of the world, which goes on counting for itself."""
        other = FileWatch(world, self.number, self.error)
        other.calls = list(self.calls)
        return other

    @property
    def fails(self) -> tuple[int, str]:
        """For the next run: the number counts from its beginning, and 0 is none."""
        return max(self.number - len(self.calls), 0), self.error

    def notes(self, calls: list[tuple[Any, ...]]) -> None:
        for call in calls:
            self.calls.append(told(self.world, len(self.calls) + 1, call))


def each_failed_syscall(world: World, outcome: Callable[[World], object], error: str,
                        only: Optional[Callable[[FileSyscall], object]]) -> FailedSyscalls:
    calls, seen, runs = _each_call(world, outcome, error, lambda c: error in c.errors and (only is None or only(c)))
    return FailedSyscalls(seen, calls, runs, error)


def _each_call(world: World, outcome: Callable[[World], object], error: str,
               is_wanted: Callable[[FileSyscall], object]) -> tuple[list[FileSyscall], object, list[FailedSyscall]]:
    """The calls of a run, what it came to, and a run for each wanted call in which `error` befalls that one."""
    def run(number: int) -> tuple[FileWatch, Callable[[], object]]:
        copy = world.copy()
        copy._file_watch = watch = FileWatch(copy, number, error)
        return watch, lambda: outcome(copy)

    baseline, runs_it = run(0)
    seen = runs_it()
    runs = []
    for call in baseline.calls:
        if not is_wanted(call):
            continue
        watch, runs_it = run(call.number)
        came = came_to(runs_it)
        # Up to the call that failed nothing differs, unless `outcome` depends on more than its world.
        if [c._same() for c in watch.calls[:call.number]] != [c._same() for c in baseline.calls[:call.number]]:
            raise ValueError(f"the run with a fault at {call} differs from the baseline before that call: `outcome` must depend only on the "
                             "world it is given")
        runs.append(FailedSyscall(call, came))
    return baseline.calls, seen, runs


class IoCall(NamedTuple):
    """A read or write that could transfer fewer bytes than it did: an entry of `ShortTransfers.calls`.

    number: its place among such calls of the run, from 1.
    thread: the thread that makes it.
    call: `read` or `write`.
    path: the file, the address at the other end of the connection, `(pipe)`, or `(console)`.
    size: how many bytes it transfers in full.
    location: where the thread stands in the innermost method that is not the JDK's, such as `shop.Store.load:15`, if anywhere."""

    number: int
    thread: Thread
    call: str
    path: str
    size: int
    location: Optional[str]

    def __str__(self) -> str:
        what = f"{self.call} of {self.size} bytes {'from' if self.call == 'read' else 'to'} {self.path}"
        return f"call {self.number}, {what}{f' at {self.location}' if self.location else ''}"


class ShortTransfer(NamedTuple):
    """A run in which one read or write was short, and its outcome."""

    call: IoCall
    outcome: object


class ShortTransfers(Compared[ShortTransfer]):
    """The results of `World.each_short_io`.

    baseline: the outcome with every read and write in full.
    calls: the reads and writes of that run that could be short, in order.
    runs: a `ShortTransfer` for each call that was cut short, each in a run of its own.
    different: those of `runs` whose outcome differs from the baseline.

    `print` shows the baseline, the number of runs, and each run that differs."""

    def __init__(self, baseline: object, calls: list[IoCall], runs: list[ShortTransfer], count: int):
        super().__init__(baseline, runs)
        self.calls, self._count = calls, count

    def __str__(self) -> str:
        head = (f"cut {len(self.runs)} of {len(self.calls)} reads and writes short, one per run, to {self._count} "
                f"byte{'s' * (self._count != 1)}; {self._differ()}")
        return "\n".join([head, *(f"{r.call}: {r.outcome!r}" for r in self.different)])

    def __repr__(self) -> str:
        return f"<{len(self.runs)} short transfers, {len(self.different)} differ>"


def each_short_io(world: World, outcome: Callable[[World], object], count: int,
                  only: Optional[Callable[[IoCall], object]]) -> ShortTransfers:
    if count < 1:
        raise ValueError(f"count={count}: at least 1")

    def told_io(c: FileSyscall) -> IoCall:
        return IoCall(c.number, c.thread, c.call, c.path, c.size, c.location)

    calls, seen, runs = _each_call(world, outcome, f"short {count}", lambda c: only is None or only(told_io(c)))
    return ShortTransfers(seen, [told_io(c) for c in calls], [ShortTransfer(told_io(r.call), r.outcome) for r in runs], count)


class PowerCut(NamedTuple):
    """A power cut, and the outcome after it.

    call: the call before which the power failed; `None` at the end of the run.
    files: what the disk kept, as `Machine.after_power_cuts` gives it."""

    call: Optional[FileSyscall]
    files: dict[str, Optional[bytes]]
    outcome: object


class PowerCuts(Compared[PowerCut]):
    """The results of `Machine.each_power_cut`.

    baseline: the outcome after a power cut at the end, when all that was written is safe.
    calls: the calls that change files in the directory, in order.
    runs: a `PowerCut` for each state that a power cut before one of the calls, or at the end, can leave.
    different: those of `runs` whose outcome differs from the baseline.

    `print` shows the baseline, the number of runs, and each run that differs."""

    def __init__(self, baseline: object, calls: list[FileSyscall], runs: list[PowerCut]):
        super().__init__(baseline, runs)
        self.calls = calls

    def __str__(self) -> str:
        head = f"cut the power in {len(self.runs)} states around {len(self.calls)} calls that change files; {self._differ()}"
        return "\n".join([head, *(f"{f'before {r.call}' if r.call else 'at the end'}, with {_files(r.files)}: {r.outcome!r}" for r in self.different)])

    def __repr__(self) -> str:
        return f"<{len(self.runs)} power cuts, {len(self.different)} differ>"


def each_power_cut(machine: Machine, directory: str, outcome: Callable[[World], object], only: Optional[Callable[[FileSyscall], object]],
                   until: object, seconds: Optional[float], max_states: int, representative: bool) -> PowerCuts:
    world = machine._world.copy()
    machine = world.machines[machine.number]
    # With nothing else in the world, the program after the cut can only see the files, and `outcome` the console too.
    is_alone = len(world.machines) == 1 and not world._attached
    seen: list[tuple[str, dict[str, Optional[bytes]]]] = []
    calls: list[FileSyscall] = []
    runs: list[PowerCut] = []

    def cut(call: Optional[FileSyscall]) -> None:
        for files in machine.after_power_cuts(directory, max_states, representative=representative):
            if is_alone and (machine.console, files) in seen:
                continue
            seen.append((machine.console, files))
            copy = world.copy()
            copy.machines[machine.number].fail_power(directory, files)
            runs.append(PowerCut(call, files, came_to(lambda: outcome(copy))))

    ends = points_by_thread(until)
    before: list[Thread] = []
    left = seconds
    while True:
        ended = world._run_to([([], changes_file(directory)), *ends], ["disk"], max_steps=100_000_000, seconds=left, past=before)
        left = None if left is None else max(left - ended.seconds, 0.0)
        if ended.reason == "limit":
            raise ValueError(f"the program did not end; give a stop condition with `until` or `seconds`: {ended}")
        if ended.thread is None or ended.point != changes_file(directory):
            break
        before = [ended.thread]
        stands_before = world._native.file_syscall(ended.thread.who)
        assert stands_before is not None, "it is at the point"
        call = told(world, len(calls) + 1, stands_before)
        if ended.thread.process.machine.number != machine.number:
            continue
        calls.append(call)
        if only is None or only(call):
            cut(call)
    cut(None)
    world.run(hold=["time", *world.threads])
    machine.fail_power()
    return PowerCuts(outcome(world), calls, runs)


def _files(files: dict[str, Optional[bytes]]) -> str:
    def short(b: Optional[bytes]) -> str:
        return "a directory" if b is None else repr(b[:30]) + (f"... ({len(b)} bytes)" if b[30:] else "")
    return ", ".join(f"{path} {short(b)}" for path, b in files.items()) or "no files"
