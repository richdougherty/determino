"""A machine: its processes, disk, clock, and console."""

from __future__ import annotations

import ipaddress
from datetime import datetime
from typing import TYPE_CHECKING, Callable, Iterable, Mapping, Optional, Union

from . import _cached
from ._failed import FileSyscall, PowerCuts, each_power_cut
from ._points import Point
from ._process import Process, _ProcessBase
from ._scripted import ScriptedProcess
from ._thread import Thread
from ._files import FileState
from ._times import time_text
from ._usage import ClockState

if TYPE_CHECKING:
    from ._world import World


def strings(**given: Iterable[str]) -> list[str]:
    """The list that was given under this name. A single string is an error, since it would be taken for a list of its letters."""
    (name, words), = given.items()
    if isinstance(words, str):
        raise TypeError(f"{name}={words!r}: expected a list of strings, such as [{words!r}]")
    return list(words)


def environment_lines(environment: Mapping[str, str]) -> list[str]:
    return [f"{name}={value}" for name, value in environment.items()]


class Machine(_ProcessBase):
    """One machine in a world. Methods for threads, objects, and code apply to its first process, except `threads`; see
    `processes` for other processes."""

    def __init__(self, world: World, number: int):
        self._world, self.number, self._id = world, number, (number, 0)

    @property
    def world(self) -> World:
        return self._world

    @property
    def threads(self) -> list[Thread]:
        """Live threads across all processes on this machine."""
        return [t for t in self._world.threads if t.who[0] == self.number]

    @property
    def processes(self) -> list[Process]:
        """All processes since boot, including those that have ended."""
        return [self._world._process(self.number, p) for p in range(self._world._native.processes(self.number))]

    def scripted_process(self, name: str, *, arguments: Iterable[str] = ()) -> ScriptedProcess:
        """Adds a scripted process, which does what the methods of `ScriptedProcess` tell it.

        name, arguments: command name and arguments visible to others via `ProcessHandle.info()`."""
        return ScriptedProcess(self._world, self.number, self._world._native.add_scripted(self.number, name, strings(arguments=arguments)))

    def register_program(self, path: str) -> None:
        """Registers a scripted program at this path. When a program under test starts it (such as via `ProcessBuilder`), the
        new process does nothing until driven by the script, and appears at the end of `processes` as a `ScriptedProcess`."""
        self._world._native.program(self.number, path)

    def java(self, main: str = "", *, files: Optional[str] = None, class_path: Optional[str] = None,
             arguments: Iterable[str] = (), options: Iterable[str] = (), environment: Optional[Mapping[str, str]] = None,
             seed: Optional[int] = None, stack: int = 0, heap: int = 0, start: bool = True) -> Process:
        """Starts another JVM process using the same JDK. It shares the machine's disk, network, clocks, and console.

        files: a directory of more class files or a jar to place on the disk; otherwise it uses what is already there.
        class_path: defaults to the first process's class path.
        environment: defaults to the first process's environment.

        Other parameters match `World.java`. On power failure, only the first process starts again."""
        _cached.note_input(files)
        number = self._world._native.java_on(self.number, main, files, class_path, strings(arguments=arguments), strings(options=options),
                                             None if environment is None else environment_lines(environment), seed, stack, heap, start)
        return Process(self._world, self.number, number)

    @property
    def console(self) -> str:
        """What all processes on this machine wrote to the console."""
        return self._world._native.console(self.number)

    def outputs(self, words: str) -> Point:
        """A point, for a run until this machine writes these words to its console."""
        return Point("says", self.number, words)

    def set_terminal(self, columns: int, rows: int) -> None:
        """Makes the console a terminal of the given size on Linux. Programs can then read single keys,
        set terminal modes with `stty`, and open `/dev/tty`. Input from `send_input` passes through
        those modes: typed text is echoed, and "\\x03" is Ctrl+C. If the console is already a
        terminal, this resizes it and sends SIGWINCH."""
        self._world._native.set_terminal(self.number, columns, rows)

    @property
    def screen(self) -> list[str] | None:
        """The lines displayed by the terminal, without colours, or None if the console is not a terminal."""
        return self._world._native.screen(self.number)

    @property
    def cursor(self) -> tuple[int, int] | None:
        """The terminal cursor's row and column, zero-based."""
        return self._world._native.cursor(self.number)

    def send_input(self, words: str) -> None:
        """Sends typed input to the console."""
        self._world._native.types(self.number, words)

    @property
    def files(self) -> list[str]:
        """Current file paths on this machine's disk, excluding JDK files."""
        return self._world._native.files(self.number)

    def read_file(self, path: str) -> Optional[bytes]:
        return self._world._native.file(self.number, path)

    def list_files(self, directory: str = "/") -> list[FileState]:
        """Lists the files at and under a directory, sorted by path, with the state of each in the page cache and on the disk
        (`FileState`). `print(*machine.list_files("/data"), sep="\\n")` shows what a power failure would lose. The JDK's own files
        are not included."""
        found = self._world._native.list_files(self.number, directory)
        return [FileState(*of[:5], *of[5], of[6], of[7] / 1e9, {page: "writeback" if sent else "dirty" for page, sent in pages}, *durable)
                for of, pages, durable in found]

    def after_power_cuts(self, directory: str, max_states: int = 10_000, *, representative: bool = False) -> list[dict[str, Optional[bytes]]]:
        """Possible directory states if power fails now: one dict of paths and contents for each way pending disk operations may
        have completed in full or in part. Subdirectories map to None. The first dict represents no further disk writes
        completing.

        Checks at most the given number of disk states; an error if that is not enough. `world.step` can complete some pending
        operations beforehand.

        representative: returns a subset of the states, whose size grows with the amount of pending data and not with its
            combinations, so `max_states` does not apply. The subset has the states in which the disk wrote nothing
            further, wrote everything in order up to each step (with and without changes to names and sizes), wrote every
            pending page except one, or wrote only that one page."""
        found = self._world._native.after_power_cuts(self.number, directory, None if representative else max_states)
        if found is None:
            raise ValueError(f"more than {max_states} disk states are reachable from here: `representative=True` returns a subset of them")
        return found

    def write_file(self, path: str, contents: Optional[bytes]) -> None:
        """Places a file on disk before anything runs; passing None creates a directory, matching `after_power_cuts`."""
        self._world._native.put(self.number, path, contents)

    @property
    def quirks(self) -> dict[str, bool]:
        """Modelled faults of real JVMs and systems, and whether each is enabled on this machine. `World.java` can toggle them."""
        return dict(self._world._native.quirks(self.number))

    def advance_clock(self, seconds: float) -> None:
        """Moves this machine's clocks forward, the monotonic clock and the wall clock. No thread runs and no other machine's clocks
        move. Everything that falls due in between is due at once, as after a pause of a virtual machine; `World.advance_time`
        stops at each instead."""
        if seconds < 0:
            raise ValueError("the monotonic clock never goes back; shift_wall_clock moves the wall clock alone")
        self._world._native.tick(self.number, round(seconds * 1e9))

    @property
    def clock(self) -> ClockState:
        """The machine's processor cycles, monotonic clock and wall clock."""
        cycles, hertz, pace, monotonic, wall = self._world._native.clock(self.number)
        return ClockState(cycles, hertz, pace, monotonic / 1e9, wall / 1e9)

    def shift_wall_clock(self, seconds: float) -> None:
        """Moves the machine's wall clock alone, forward or back."""
        self._world.step(f"set {self.number}/{round(seconds * 1e9)}")

    def set_wall_clock(self, time: Union[datetime, str]) -> None:
        """Sets the machine's wall clock to a time: a `datetime` with a time zone, or text such as `"2028-02-29T23:59:50Z"`."""
        self._world._native.set_wall_clock(self.number, time_text(time))

    @property
    def address(self) -> str:
        """The machine's IPv4 address, for example `"10.0.0.1"`."""
        return str(ipaddress.IPv4Address(self._world._native.address(self.number)))

    @property
    def ipv6_address(self) -> Optional[str]:
        """The IPv6 address other machines reach this one at, for example `"fd00::1"`; `None` without `ipv6=True`."""
        return self._world._native.ipv6_address(self.number)

    def set_processors(self, count: int) -> None:
        """Changes the number of processors the machine's programs see from now on, like changing a running container's limit."""
        self._world.step(f"processors {self.number}/{count}")

    def fail_power(self, directory: Optional[str] = None, files: Optional[dict[str, Optional[bytes]]] = None) -> None:
        """Simulates a power failure and reboot. Starts with what the disk kept if no further writes completed, or with the files
        from a state returned by `after_power_cuts(directory)`. The clock continues advancing."""
        self._world.step(f"power {self.number}")
        if directory is not None:
            self._world._native.replace(self.number, directory, files or {})

    def each_power_cut(self, directory: str, outcome: Callable[[World], object], *, only: Optional[Callable[[FileSyscall], object]] = None,
                       until: object = None, seconds: Optional[float] = None, max_states: int = 10_000,
                       representative: bool = False) -> PowerCuts:
        """Runs a copy of the world to its end, and cuts this machine's power before each system call that changes a file in the
        directory, and at the end. For each state that the disk can have kept (`after_power_cuts`), a copy restarts the
        machine with it, and `outcome` says what the program makes of it. The machine needs a disk with a file system's rules,
        such as `disk="ext4"`.

        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too, so it can
            assert. The console still has what the program printed before the cut, so it can check that what was reported
            as saved is there.
        only: cuts the power only before the calls for which this returns true, and at the end.
        until, seconds: where the run ends, as for `World.run`, if the program does not end by itself.
        max_states: how many disk states are tried at each call; an error if that is not enough.
        representative: tries a subset of the states at each call, as `after_power_cuts` describes, for programs that write much at once."""
        return each_power_cut(self, directory, outcome, only, until, seconds, max_states, representative)

    def limit_disk_space(self, pages: Optional[int]) -> None:
        """Limits free disk space to the given number of 4096-byte pages. On Linux, a write with room for part of its bytes
        writes only those, and the next write fails; on macOS and Windows, a write that does not fit writes nothing. Passing
        None removes the space limit."""
        self._world.step(f"disk-space {self.number}/{-1 if pages is None else pages}")

    def set_disk_latency(self, seconds: float) -> None:
        """Sets how long each call that waits for the machine's drive takes: `FileChannel.force`, `FileDescriptor.sync`,
        `MappedByteBuffer.force`, and writes to a file opened with `SYNC` or `DSYNC`. Other reads and writes use the page
        cache and take no time. The data is safe on the drive only when the call returns. The configured latency persists
        across power failures; `0` clears it."""
        if seconds < 0:
            raise ValueError("latency cannot be negative")
        self._world.step(f"disk-latency {self.number}/{round(seconds * 1e9)}")

    @property
    def disk_latency(self) -> float:
        """The latency that `set_disk_latency` has set, in seconds."""
        return self._world._native.disk_latency(self.number) / 1e9

    def limit_disk_bandwidth(self, bytes_per_second: Optional[int]) -> None:
        """Limits how much data the machine's drive writes per second. A call that waits for the drive (see `set_disk_latency`) then
        also takes the time to write its data: for `FileChannel.force` the file's dirty pages, for a file opened with `SYNC` the
        bytes of the write. The calls share the drive and are served one after another, so a small `force` waits for a large one
        that began before it. `None` removes the limit. Dirty pages are known only on a disk with the rules of a file system, such
        as `disk="ext4"`."""
        if bytes_per_second is not None and bytes_per_second < 1:
            raise ValueError("bandwidth must be positive, or None for no limit")
        self._world.step(f"disk-bandwidth {self.number}/{bytes_per_second or 0}")

    @property
    def disk_bandwidth(self) -> Optional[int]:
        """The limit that `limit_disk_bandwidth` has set, in bytes per second."""
        return self._world._native.disk_bandwidth(self.number) or None

    def limit_open_files(self, count: Optional[int]) -> None:
        """Limits how many files, sockets and pipes each process of the machine can have open, like `ulimit -n`. At the limit,
        opening another fails with "Too many open files"; on Windows, a file fails with "The system cannot open the file".
        A limit below what is already open closes nothing. It stays after a power failure. Passing None restores the usual
        limit of 1024."""
        self._world.step(f"open-files {self.number}/{-1 if count is None else count}")

    def check_native_memory(self, *, on_error: str = "stop", reuse_addresses: bool = False, uninitialized_reads: bool = False) -> None:
        """Sets what happens from now on with the memory outside the heap of the machine's JVMs. A call replaces the whole setting;
        what a new world has are the defaults.

        on_error: `"stop"` raises `NativeMemoryError` when a thread is about to use memory after it was freed or unmapped, to
        access memory beside a block, or to free what is no block. `"report"` adds the error to `Process.native_memory_errors`
        and lets the run go on: the access uses the old bytes, as it often does on a real JVM, and a wrong free does nothing.
        The run still raises where there is nothing to go on with: an unmapped address, or one that is in no block.

        reuse_addresses: an allocation gets the block that was freed last, if it had about the same size (the same multiple of
        16 bytes), with the bytes it still holds, as from a usual `malloc`. A thread that kept the old address then reads and
        changes the new owner's data, which is no error that could be found. Otherwise no address is ever given out twice.

        uninitialized_reads: reading a byte that nobody has written since it was allocated is an error, too. It counts for
        blocks allocated from now on. `Unsafe.copyMemory` from one block to another copies unwritten bytes as unwritten."""
        if on_error not in ("stop", "report"):
            raise ValueError(f"on_error is \"stop\" or \"report\", not {on_error!r}")
        number = (on_error == "report") + 2 * bool(reuse_addresses) + 4 * bool(uninitialized_reads)
        self._world.step(f"native-memory {self.number}/{number}")

    def flip_bit(self, path: str, byte: int, bit: int = 0) -> None:
        """Flips one bit (0 to 7) of a byte of a file on the machine's drive, as when stored data decays. No program wrote
        it: every later read returns the changed byte, and it survives a power failure. Works on a disk without a
        file system's rules, and on ext4 for a byte whose page is not waiting to be written; raises `ValueError` otherwise."""
        number = self._world._native.file_number(self.number, path)
        if number is None:
            raise ValueError(f"{path} is not a file on the disk of machine {self.number}")
        if not self._world._native.step(f"rot {self.number}/{number}/{byte}/{bit}"):
            raise ValueError(f"cannot flip bit {bit} of byte {byte} of {path}: the bit must be 0 to 7, the byte within the file, and its page "
                             "on disk; btrfs and APFS detect flipped bits")

    def flush_stores(self) -> None:
        """Flushes all pending stores to memory so all threads see them."""
        self._world.step(f"settle {self.number}")

    def look(self, component: str) -> str:
        """Returns the state of a component as human-readable text. `determino.COMPONENTS` lists component names."""
        return self._world._native.look(component, self.number)

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Machine) and self.number == other.number and self._world is other._world

    def __hash__(self) -> int:
        return hash(self.number)

    def __repr__(self) -> str:
        return f"<machine {self.number}>"
