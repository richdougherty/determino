"""The world: machines, the network between them, and how they run."""

from __future__ import annotations

import contextlib
import fnmatch
import json
import os
from typing import Any, Callable, Iterable, Iterator, Mapping, NamedTuple, Optional, Union

from ._suggestions import SuggestsNames
from . import _cached
from ._determino import World as _NativeWorld
from ._errors import NotReached
from ._failed import (FailedSyscalls, FileSyscall, FileWatch, IoCall, ShortTransfers, each_failed_syscall,
                      each_short_io)
from ._machine import Machine, environment_lines, strings
from ._names import near
from ._times import PendingEvent, time_text
from ._network import InFlight, NetworkSummary, Sockets, SocketState
from ._analysis import Analysis
from ._altered import AlteredHit, AlteredHits, each_altered_hit
from ._traced import DelayedHit, DelayedHits, ThrownException, ThrownExceptions, Hit, Sweep, each_delayed_hit, each_thrown_exception, in_package, races_report, trace, uncaught
from ._happens_before import HappensBeforeChain, happens_before
from ._client import Client, connect_client
from ._clock_shifted import READS, ClockShift, ClockShifts, each_clock_shift
from ._points import Point, as_place, as_point, blocks, points_by_thread
from ._policy import Policy, policy_words
from ._process import Process
from ._profile import Profile
from ._native_library import Calls, NativeLibrary
from ._reasons import reasons
from ._scripted import ScriptedProcess
from ._thread import NO_LIMIT, Hold, Thread, is_pattern, several
from ._timeline import Timeline, timeline
from ._tried import TriedRace, try_race
from ._usage import MonitorState
from ._woken import each_spurious_wakeup


class Ended:
    """How a run ended. `thread` is the thread standing at a point, and `point` is that point. Without those, nothing else
    can happen except perhaps what was held (`idle`), the time it was given is over while a thread was still running (`time`), every thread that was to reach a point is blocked by a monitor
    that a held thread owns (`blocked`), or the step limit was reached (`limit`). A run also ends
    (`scripted`, with the process as `woken`) when a scripted process is woken from its wait and nothing is attached
    to it (`World.attach`), or (`native call`, with the thread) when a call of Java is over that a script made from a
    native method by hand (`NativeCall.upcall`).

    steps_by_thread: the threads that took steps in the run, each with its count, the busiest first. Steps that are no
        thread's (time, the disk, the network) are in `steps` only.
    seconds: how far the world's time advanced during the run, on the machine where it advanced furthest.
    held: the threads that reached a point of `hold_at`, in the order in which they did.
    diagnostics: possible reasons why a run reached none of its points, in words, which `str` includes: a point names a class,
        method, field or line that nothing loaded so far has, a thread waits for a lock that a held thread has, or was held
        itself or has ended, a played server has a reply pending, or the program has ended or has an exception on its console."""

    def __init__(self, reason: str, thread: Optional[Thread], point: Optional[Point], steps: int,
                 steps_by_thread: Iterable[tuple[Thread, int]] = (), seconds: float = 0.0, diagnostics: Iterable[str] = ()):
        self.reason, self.thread, self.point, self.steps = reason, thread, point, steps
        self.steps_by_thread = sorted(steps_by_thread, key=lambda t: -t[1])
        self.seconds = seconds
        self.diagnostics = list(diagnostics)
        self.woken: Optional[Process] = None
        self.held: list[Thread] = []

    def __bool__(self) -> bool:
        return self.thread is not None

    def __repr__(self) -> str:
        where = f"{self.thread} at {self.point or 'the end of a call from native code'}" if self.thread else self.reason
        spent = self._spent() if self.reason == "limit" else ""
        return f"<{where} after {self.steps} steps{spent}{''.join('; ' + d for d in self.diagnostics)}>"

    def _spent(self) -> str:
        """Where a run that reached its limit spent its steps, and how far time advanced: what a script needs to see that a
        timer thread kept the run alive."""
        most = [f"{100 * n // max(self.steps, 1)}% {t.name or t._step_id}" for t, n in self.steps_by_thread[:3]]
        time = f"; {self.seconds:.6g} s of the world's time" if self.seconds >= 0.001 else ""
        return (": " + ", ".join(most) if most else "") + time


class Rest:
    """Why nothing goes on in a world, or that something does.

    kind: "goes" if a thread can do its next step; "over" if no thread is left; "deadlock" if `threads` wait for one another
        in a circle; "time" if only time is left, and the ticks in `steps` end the first wait of each machine; "held" if no
        thread can go but the machines have the `steps` left (stores that wait, packets on their way, disk writes); "waits"
        if threads wait for what nothing in the world brings, such as input, a peer or a `notify`.
    threads: the threads of a deadlock.
    steps: the steps that are left, in the form `World.step` accepts.

    `str(rest)` says the same in words, with a line for each thread that waits and for whom."""

    def __init__(self, kind: str, threads: list[Thread], steps: list[str], shown: str):
        self.kind, self.threads, self.steps, self._shown = kind, threads, steps, shown

    def __str__(self) -> str:
        return self._shown

    def __repr__(self) -> str:
        return f"<rest {self.kind}>"


class Waits:
    """A thread of a JVM and what it waits for.

    state: RUNNABLE, BLOCKED, WAITING or TIMED_WAITING, as `java.lang.Thread.State` names them.
    on: the monitor or lock that it waits for, such as `java.lang.Object@4711`, if any; or `initialization of A`, if
        another thread is initializing the class A, which it needs. The state is then RUNNABLE, as a JVM has it.
    owner: the thread that has that monitor or lock, or that initializes the class, if one does."""

    def __init__(self, thread: Thread, state: str, on: Optional[str], owner: Optional[Thread]):
        self.thread, self.state, self.on, self.owner = thread, state, on, owner

    def __repr__(self) -> str:
        on = f" on {self.on}" if self.on else ""
        return f"<{self.thread} {self.state}{on}{f', held by {self.owner}' if self.owner else ''}>"


class Fault(NamedTuple):
    """A fault that can be brought about now: one entry of `World.faults`.

    part: the part of the world it belongs to: "network", "call", "thread", "process" or "machine".
    step: the step as text for `World.step`, such as `lose 3`, `fail 0/0/0/EPIPE` or `power 0`.
    description: the step and what it does, as `World.describe` returns it."""

    part: str
    step: str
    description: str


class Traffic(NamedTuple):
    """Bytes that a thread read from a connection or wrote to it in one step: one entry of `World.traffic`.

    thread: the thread, as (machine, process, thread).
    step: the world's step count at that step.
    shown: the thread and where it stood, such as `0/0/1 "worker" at shop.Client.ask:31, step 350102`.
    sent: whether the thread wrote the bytes; otherwise it read them.
    local: the address and port of the thread's end of the connection.
    remote: the address and port of the other end.
    data: the bytes."""

    thread: tuple[int, int, int]
    step: int
    shown: str
    sent: bool
    local: str
    remote: str
    data: bytes

    def __str__(self) -> str:
        return f"{self.local} {'->' if self.sent else '<-'} {self.remote} {self.data!r}  {self.shown}"


class Access(NamedTuple):
    """One access to a value, in a `Race` or a `LostUpdate`.

    thread: the thread, as (machine, process, thread).
    name: the thread's name.
    op: `load`, `store`, `swap` for a compare-and-swap, or `call` for a call of an `exclusive_calls` method (`World.detect_races`).
    location: where the thread stood, such as `shop.Till.pay:15`; in a method of the JDK also the program's line that called it,
        as `java.util.ArrayList.add:483 from shop.Till.pay:15`.
    step: the world's step count at that step."""

    thread: tuple[int, int, int]
    name: str
    op: str
    location: str
    step: int

    def __str__(self) -> str:
        return f"{self.op} by {self.name or '/'.join(map(str, self.thread))} at {self.location}, step {self.step}"


class LoggedAccess(NamedTuple):
    """One access to a value: one entry of `World.access_log`.

    name: the value, such as `shop.Till@179784.balance`.
    access: which thread, whether it is a `load`, a `store`, or a `swap`, where, and at which step (`Access`).
    loaded: what it loaded, as a debugger writes it: `3`, `true`, `null`, `"closed"`, or `shop.Till@179784`. None for a store.
    stored: what it stored. None for a load, and for a compare-and-swap that found another value than expected.
    is_stale: whether it loaded another value than the last store before it stored."""

    name: str
    access: Access
    loaded: Optional[str]
    stored: Optional[str]
    is_stale: bool

    def __str__(self) -> str:
        a = self.access
        what = " -> ".join(v for v in (self.loaded, self.stored) if v is not None)
        failed = ", not swapped" if a.op == "swap" and self.stored is None else ""
        stale = ", stale" if self.is_stale else ""
        return f"{a.step}  {a.name}  {a.op} {self.name}: {what or 'deferred'}{failed}{stale}  at {a.location}"


class Bookmark(NamedTuple):
    """A named place in a world's history: an entry of `World.bookmarks`.

    step: how many steps threads had done by then, as `Access.step` counts them.
    note: what was written about it.
    thread: the `Thread` to look at there, if one was given."""

    name: str
    step: int
    note: str
    thread: Optional[Thread]


class UnpairedCall(NamedTuple):
    """A call of one of two methods that belong together, without the other: one entry of `World.unpaired_calls`.

    object: what was acquired, such as `shop.Connection@4711`.
    call: which thread called the method, and where (`Access`).
    is_release: whether it is a call of `release`, with nothing to release. Otherwise it is one of `acquire`, not released so far.
    earlier: the call that had released the object before, if there is one (`Access`)."""

    object: str
    call: Access
    is_release: bool
    earlier: Optional[Access]

    def __str__(self) -> str:
        c, e = self.call, self.earlier
        if not self.is_release:
            return f"{self.object} is not released: acquired by {c.name} at {c.location}, step {c.step}"
        before = f": already released by {e.name} at {e.location}, step {e.step}" if e else ": not acquired before"
        return f"{self.object} is released by {c.name} at {c.location}, step {c.step}{before}"


class UnsyncedOutput(NamedTuple):
    """Output of a thread that had changed a file before, when a power failure would still have undone that change: one entry of
    `World.unsynced_outputs`.

    path: the file.
    write: the last call by which the thread changed the file (`Access`, with an op such as `write`, `create` or `rename`).
    destination: `console`, or the addresses of a socket, such as `10.0.0.1:5000 -> 10.0.0.2:80`.
    output: the first output at this place after that write (`Access`).
    times: how often there was output at this place after a write at that place."""

    path: str
    write: Access
    destination: str
    output: Access
    times: int

    def __str__(self) -> str:
        w, o, times = self.write, self.output, f" ({self.times} times)" if self.times > 1 else ""
        return f"{o.name} writes to {self.destination} at {o.location}{times}, step {o.step}, while its {w.op} of {self.path} at {w.location}, step {w.step}, is not durable"


class MissedNotification(NamedTuple):
    """A thread that waits for a notification which came before it waited: one entry of `World.missed_notifications`.

    thread: the thread that waits (`Thread`).
    monitor: the object or the `Condition` that it waits on, such as `shop.Till@4711`.
    location: where the program waits, such as `shop.Till.await:15`.
    notification: the last notification of the monitor, when no thread was waiting: which thread, where, and at which step (`Access`,
        with the op `notify`, also for `notifyAll`, or `signal`)."""

    thread: Thread
    monitor: str
    location: str
    notification: Access

    def __str__(self) -> str:
        n, done = self.notification, "signalled" if self.notification.op == "signal" else "notified"
        return f"{self.thread.name} is waiting on {self.monitor} at {self.location}, last {done} by {n.name} at {n.location}, step {n.step}, while no thread was waiting"


class LockAcquisition(NamedTuple):
    """A lock that a thread acquired, or waited for, in a `NestedAcquisition`.

    lock: the monitor's object, or the lock of `java.util.concurrent`, such as `shop.Account@4711`.
    access: which thread, where in the program, and at which step (`Access`, with the op `acquire`).
    stack: the calls that acquired it, innermost first, each as `shop.Till.pay:15`."""

    lock: str
    access: Access
    stack: list[str]


class NestedAcquisition(NamedTuple):
    """A thread that acquired a lock while it held another: one part of a `LockOrderInversion`.

    held: the lock that it held.
    acquired: the lock that it acquired then."""

    held: LockAcquisition
    acquired: LockAcquisition

    def __str__(self) -> str:
        a, h = self.acquired, self.held
        return f"{a.access.name} acquires {a.lock} at {a.access.location} while holding {h.lock} from {h.access.location}"


class LockOrderInversion(NamedTuple):
    """Threads that acquire the same locks in different orders, which can end in a deadlock: one entry of `World.lock_order_inversions`.

    acquisitions: one `NestedAcquisition` for each thread, each acquiring the lock that the next one holds.
    guard: a further lock that two of the threads held at the time, which rules out the deadlock, or None.
    times: how many such inversions there are at the same places in the code, between other locks or threads."""

    acquisitions: list[NestedAcquisition]
    guard: Optional[str]
    times: int

    def __str__(self) -> str:
        what = f"guarded by {self.guard}" if self.guard else "potential deadlock"
        times = f" ({self.times} times)" if self.times > 1 else ""
        return f"lock order inversion, {what}{times}: " + "; ".join(map(str, self.acquisitions))


class LeakedFile(NamedTuple):
    """A file, socket, selector, or pipe that a program left open: one entry of `World.leaked_files`.

    kind: `file`, `socket`, `selector`, or `pipe`.
    name: the path of a file, or the addresses of a socket, such as `10.0.0.1:40000 -> 10.0.0.2:80`.
    opened: which thread opened it, where in the program, and at which step (`Access`).
    stack: the calls that opened it, innermost first, each as `shop.Till.pay:15`.
    process: the process, as (machine, process).
    descriptor: the number that the process has for it.
    has_ended: whether the process ended with it open.
    is_reachable: whether the program could still close it, because it still has the object.
    is_jdk: whether the JDK opened it for itself."""

    kind: str
    name: str
    opened: Access
    stack: list[str]
    process: tuple[int, int]
    descriptor: int
    has_ended: bool
    is_reachable: bool
    is_jdk: bool

    def __str__(self) -> str:
        return f"{self.kind} {self.name}".rstrip() + f", opened by {self.opened.name} at {self.opened.location}, step {self.opened.step}"


class StaleLoad(NamedTuple):
    """A load that returned an older value than another thread had stored by then: one entry of `World.stale_loads`.

    name: the value, such as `shop.Till@179784.balance`.
    load, loaded: the load (`Access`) and what it returned, as a debugger writes it.
    store, stored: the last store before it, which this load did not see, and what that stored.
    times: how often a load at this place missed a store at that place."""

    name: str
    load: Access
    loaded: str
    store: Access
    stored: str
    times: int

    def __str__(self) -> str:
        times = f" ({self.times} times)" if self.times > 1 else ""
        a, b = self.load, self.store
        return (f"{self.name}: {a.name} loaded {self.loaded} at {a.location}, step {a.step}, "
                f"but {b.name} had stored {self.stored} at {b.location}, step {b.step}{times}")


class Race(NamedTuple):
    """Two accesses to one value from two threads that nothing orders, at least one of them a store: one entry of `World.races`.

    name: the value, such as `shop.Till.balance` or `java.util.ArrayList@449896.size`; for two calls of an `exclusive_calls` method
        (`World.detect_races`) the object and the method, such as `shop.Ring@449896.poll()`.
    first, second: the two accesses (`Access`), in the order in which this run did them.
    times: how often accesses at these two places raced."""

    name: str
    first: Access
    second: Access
    times: int

    def __str__(self) -> str:
        return f"{self.name}: {self.first}; {self.second}"


class LostUpdate(NamedTuple):
    """An update that can be lost: one entry of `World.lost_updates`.

    name: the value, such as `shop.Till.balance`.
    load, store: the thread's load of the value and its later store to it (`Access`).
    other: a store of another thread that can happen between the two, wherever it was in this run."""

    name: str
    load: Access
    store: Access
    other: Access

    def __str__(self) -> str:
        return f"{self.name}: {self.load}; {self.store}; in between: {self.other}"


class World(SuggestsNames):
    """Emulated machines and the network between them. A new world has no machines: `java`, `machine`, and `toy` each
    add one. Nothing happens in it except by `run` and `step`, and by the methods of its machines and threads that use them."""

    def __init__(self) -> None:
        self._native = _NativeWorld()
        self._profile: Optional[Profile] = None
        #: Notes the calls that change files, and lets one fail, during `each_failed_syscall`.
        self._file_watch: Optional[FileWatch] = None
        self._attached: dict[tuple[int, int], Callable[[], object]] = {}
        self._follows: dict[tuple[int, int], Callable[[World], object]] = {}
        self._libraries: dict[tuple[int, int], list[NativeLibrary]] = {}
        self._native_calls = Calls()
        # Whether an `Analysis` made it: it has no history, but what was asked for is noted.
        self._is_analyzed = False

    @contextlib.contextmanager
    def profile(self, every: int = 1009) -> Iterator[Profile]:
        """Context manager that profiles steps executed by threads inside the block, however they are run:

            with world.profile() as p:
                world.run()
            print(p)

        Samples one of every `every` steps. The run matches one without profiling, and identical runs produce the same profile.
        Steps run via `World.step` and `Thread.step` are excluded. For a run that is over, see `history_profile`."""
        before, self._profile = self._profile, Profile(every)
        try:
            yield self._profile
        finally:
            self._profile = before

    def java(self, files: str, main: str = "", *, class_path: Optional[str] = None, memory: str = "plain",
             jdk: Optional[str] = None, name: Optional[str] = None, seed: Optional[int] = None, stack: int = 0,
             heap: int = 0, gc: Optional[bool] = None, disk: Optional[str] = None,
             pace: Optional[int] = None, start_time: Union[datetime, str, None] = None, options: Iterable[str] = (), arguments: Iterable[str] = (),
             environment: Mapping[str, str] = {},
             processors: Optional[int] = None, user: Optional[int] = None, working_directory: Optional[str] = None,
             bits: Optional[int] = None, ipv6: bool = False,
             quirks: Mapping[str, bool] = {}, jvm: str = "hotspot", start: bool = True, os: str = "emulated") -> Machine:
        """Creates a machine that runs a Java program.

        files: a directory of class files, a jar, or a class path of several separated by `os.pathsep`.
        class_path: names within that directory, separated by commas.
        memory: plain, x86, s390x, views, jam, arm, arm-8.0, arm-neoverse, armv7, riscv, or power; the last six also accept -interpreted or
            -mixed.
        jdk: directory of a JDK (version 17 for Linux, or 21 and later), defaulting to JAVA_HOME. The machine uses the OS targeted by this JDK:
            Linux, macOS, or Windows 11. Or the directory of an Android 17 system's files: then `files` is a jar with DEX files.
        jvm: hotspot, or openj9 for OpenJ9's rules under the JDK's classes: monitor and notification order, reference handling,
            and JVM identity and messages. Requires JDK 21 or 25, or a Semeru JDK 17, for Linux. Or art, for a `jdk` that is the
            directory of an Android 17 system.
        options: options for the `java` command, such as -Dname=value and module options.
        arguments: arguments passed to `main`.
        processors: number of processors reported to the program (default 4).
        user: number of the user that programs run as (default 1000, on macOS 501). 0 is root, whom file permissions don't bind.
        working_directory: absolute path of the directory that programs start in, created if missing. By default `/app` (`C:\\app` on
            Windows), where their own files are.
        bits: 32 for a 32-bit processor (x86 or ARM depending on `memory`). Forced to 32 with a 32-bit JDK or on armv7;
            requires a Linux JDK.
        ipv6: enables IPv6, as on most real machines: ::1 for localhost, and an address such as fd00::1 for other machines.
        environment: environment variables returned by `System.getenv`, empty by default.
        quirks: JVM and system faults to enable or disable by name: {"c1-keeps-own-stores": False}. Unspecified quirks match
            the JDK release. `machine.quirks` lists them.
        seed: seed for values that vary between machines and runs, such as random numbers, identity hashes, and directory entry
            order. Without one, a world's second machine gets 1 and so on, so no two use the same seed.
        pace: nanoseconds elapsed per step. Defaults to 0: time stands still while anything can run, so a program that loops
            until elapsed time passes never ends.
        start_time: what the wall clock says at first: a `datetime` with a time zone, or text such as `"2028-02-29T23:59:50Z"`. By
            default 2026-01-01T00:00:00Z, never the real time.
        start: when True, starts the JVM up to the main class; when False, leaves the JVM unstarted.
        stack: maximum call depth per thread; 0 uses the interpreter stack capacity from `-Xss` in `options` or the default size.
        heap: maximum heap size in bytes; 0 uses `-Xmx` in `options` or one quarter of the machine's 8 GB.
        gc: whether `collect` can be called.
        disk: ext4, btrfs, or apfs filesystem rules for what survives a power failure, or None if all writes are durable at once.
        os: "emulated", or "host-passthrough" to use the host's operating system in place of an emulated one.

        With os="host-passthrough", the program uses the host's files, network, clock, terminal, user, and environment, from the Python
        process's current directory. File writes and network sends are real, and child processes are real OS processes. Only the JVM,
        its threads, and its memory are emulated. Threads can still be held, stopped at a point, and inspected, but external side
        effects cannot be undone. If `world.history = True` is set before running, inputs from the host are recorded. A `copy` of the
        world (or a saved and loaded world) then acts as a recording: it can go backward and forward along the recorded run without
        using the host. A world can have one such machine alongside emulated ones. Supported on Linux and macOS with a JDK for the host.

        `files` is then a class path as `java` takes it; without `main`, it is a jar with its own main class. `pace` defaults to 100
        and counts processor time only; the wall clock is the host's. `processors` defaults to the host's count. The JVM is not started.
        Settings that describe the emulated system, such as `disk`, `start_time`, or `user`, are refused."""
        if os not in ("emulated", "host-passthrough"):
            raise ValueError(f'os must be "emulated" or "host-passthrough", not {os!r}')
        if os == "host-passthrough":
            return self._java_on_host(files, main, memory, jdk, jvm, seed, gc, pace, options, arguments, processors, class_path=(class_path, None),
                                      name=(name, None), stack=(stack, 0), heap=(heap, 0), disk=(disk, None), start_time=(start_time, None),
                                      environment=(environment, {}), user=(user, None), working_directory=(working_directory, None),
                                      bits=(bits, None), ipv6=(ipv6, False), quirks=(quirks, {}), start=(start, True))
        if seed is None and self._native.machines:
            seed = self._native.machines
        for path in (files, jdk or _cached.default_jdk()):
            _cached.note_input(path)
        number = self._native.java(files, main, class_path, memory, jdk, name or self._next_name(), seed, stack, heap, gc,
                                   disk, pace, time_text(start_time) if start_time else None, strings(options=options), strings(arguments=arguments), environment_lines(environment), processors, user, working_directory, bits,
                                   ipv6, list(quirks.items()), start, jvm)
        return Machine(self, number)

    @classmethod
    def from_file(cls, path: str, **settings: Any) -> World:
        """A world as a file describes it: machines with their class paths, options, environment and files, as JSON. The file's format
        is in `docs/reference/world-file.md`:

            {"format": 1, "machines": [{"main": "Main", "class_path": ["classes"], "memory": "arm"}]}

        settings: parameters of `java`, and `main`, that override those of the file's only machine, such as `memory="x86"`.
            `class_path` is a list. Paths here are relative to the current directory, those in the file to the file."""
        world = cls()
        world._add_from_file(path, settings)
        return world

    def _add_from_file(self, path: str, settings: Mapping[str, Any]) -> tuple[list[str], str, list[str]]:
        """Answers which of the file's settings these took the place of, and the first machine's main class and class path."""
        over = {name: value for name, value in settings.items() if value is not None}
        for name in ("options", "arguments", "class_path"):
            if name in over:
                over[name] = strings(**{name: over[name]})
        if "class_path" in over:
            over["class_path"] = [os.path.abspath(p) for p in over["class_path"]]
        if "jdk" in over:
            over["jdk"] = {"path": os.path.abspath(over["jdk"])}
        overridden, inputs, main, class_path = self._native.add_from_file(path, json.dumps(over))
        for read in (*inputs, _cached.default_jdk()):
            _cached.note_input(read)
        return overridden, main, [str(p) for p in class_path]

    def _java_on_host(self, files: str, main: str, memory: str, jdk: Optional[str], jvm: str, seed: Optional[int], gc: Optional[bool],
                      pace: Optional[int], options: Iterable[str], arguments: Iterable[str], processors: Optional[int], **emulated: Any) -> Machine:
        for name, (value, default) in emulated.items():
            if value != default:
                raise ValueError(f'`{name}` is a setting of the emulated system (os="emulated"); with os="host-passthrough" the host provides it')
        number = self._native.java_on_host(files, main, memory, jdk, jvm, seed, gc, 100 if pace is None else pace, strings(options=options),
                                           strings(arguments=arguments), processors or os.cpu_count() or 1)
        return Machine(self, number)

    def machine(self, name: Optional[str] = None) -> Machine:
        """Creates a Linux machine on which nothing runs yet, for scripted processes (`Machine.scripted_process`)."""
        if isinstance(name, int):
            raise TypeError(f"machine() creates a machine and takes its name; machines[{name}] is one that exists")
        return Machine(self, self._native.machine(name or self._next_name()))

    def connect_client(self, port: int, machine: Optional[Machine] = None, *, name: str = "client") -> Client:
        """Connects to a server in this world, with the script as the client:

            client = world.connect_client(7000)
            print(client.request(b"PING\\r\\n"))

        The server has to listen already: run its program first. Otherwise this is a `ConnectionRefusedError`. The client is a
        scripted process on the server's own machine, so that a server that listens only on 127.0.0.1 is reached too.

        machine: the machine of the server, if the world has several.
        name: the name of the scripted process."""
        return connect_client(self, port, machine, name)

    def toy(self, program: str, *, memory: str = "plain", name: Optional[str] = None) -> Machine:
        """A machine that runs a program of the small assembler."""
        return Machine(self, self._native.toy(name or self._next_name(), memory, program))

    def _next_name(self) -> str:
        return f"m{self._native.machines}"

    # The modules of threads and processes are below this one, and ask it for what is above them.

    def _machine(self, number: int) -> Machine:
        return Machine(self, number)

    def _process(self, machine: int, number: int) -> Process:
        kind = ScriptedProcess if self._native.is_scripted((machine, number)) else Process
        return kind(self, machine, number)

    @property
    def machines(self) -> list[Machine]:
        return [Machine(self, n) for n in range(self._native.machines)]

    @property
    def threads(self) -> list[Thread]:
        """Live threads across all machines."""
        return [Thread(self, who) for who in self._native.threads() if not self._native.is_gone(who)]

    def run(self, until: object = None, *, hold: Union[Hold, Iterable[Hold]] = (), only: Union[Hold, Iterable[Hold]] = (),
            max_steps: Optional[int] = 1_000_000_000, seconds: Optional[float] = None, policy: Union[Policy, str, None] = None,
            chaos: Optional[int] = None, next_hit: bool = False, hold_at: object = None,
            when: Optional[Callable[[Thread], object]] = None) -> Ended:
        """Runs, by the world's `policy`, until a thread stands at one of the points, or nothing else can happen.

        until: a point, several points, or a dict mapping threads to their points. A thread is given as in `hold`, so by its name,
            or by a pattern for all whose names match, and it can be one that starts later: `until={"pool-*": "Shop.pay"}`.
        hold: what stands still: threads (with their unflushed stores) and any of "disk", "network", or "time". A thread
            can be given by its name, and a single one needs no list around it. A pattern such as `"pool-*"` holds every
            thread whose name matches, including threads that start during the run, such as the workers of a thread pool: `*` stands for any characters, `?` for one,
            `[abc]` for one of these. "disk" keeps unsynced writes unsafe instead of flushing pending disk work when idle (Linux
            gets to it within half a minute). "network" keeps sent socket data in flight until `step("arrive ...")` instead of
            delivering it at once, and a datagram until `step("deliver ...")`. "time" stops time from advancing when idle
            (otherwise time advances for held threads too).
        only: holds all threads except these.
        hold_at: points in the same form as `until`. A thread that reaches one of them stands still from then on, and the others go on.
            `Ended.held` lists these threads. The next run holds them again only if it has the same point in `hold_at`, or
            the threads in `hold`.
        max_steps: maximum number of steps, by default some half a minute of them, to stop a thread spinning for what never arrives.
            `None` for no limit, here and in the other methods with `max_steps`.
        seconds: maximum time to advance when nothing else can happen. If threads only wait beyond that, the run is `idle`:
            `seconds=1` for a program with a thread that checks every minute and does nothing else.
        policy: what the run does wherever nothing here says it: a `Policy`, or its text such as `"quantum=100 network=delayed"`. By
            default the world's own (`world.policy`).
        chaos: a seed for a run that is legal but unusual: threads take turns in a random order for random lengths, stores and
            network data arrive late and in pieces, reads and writes transfer only a part, and waits end early or late. A correct
            program still completes. The same seed on the same world gives the same run.
        next_hit: a thread that stands at one of the points now passes it and stops the run when it reaches a point the next
            time. Without it, such a thread ends the run at once, after 0 steps.
        when: asked of each thread that comes to a point of `until` or `hold_at`; unless it returns true the thread passes the
            point as if it were not one. With it a point can depend on values, such as which customer a clerk serves or which
            message an actor is about to handle:

                world.run(until="Shop.record", when=lambda thread: thread.evaluate("customer").startswith("ann"))

            `Thread.evaluate` raises `ValueError` where an expression can't be worked out; that is yours to catch."""
        return self._run_to(self._by_thread(until), hold, only, max_steps=max_steps, seconds=seconds, policy=policy, chaos=chaos,
                            past=self.threads if next_hit else (), hold_at=self._by_thread(hold_at), when=when)

    def _by_thread(self, until: object) -> list[tuple[Union[list[tuple[int, int, int]], str], Point]]:
        """As `points_by_thread`, with each name replaced by the live threads that have it. A pattern stays, and the name of a
        thread that doesn't live yet."""
        def live(name: str) -> Union[list[tuple[int, int, int]], str]:
            return [] if is_pattern(name) else [t.who for t in self.threads if t.name == name]
        return [(live(t) or t if isinstance(t, str) else t, p) for t, p in points_by_thread(until)]

    def run_to(self, until: object, **options: Any) -> Thread:
        """Runs as `run` does, with the same options, and returns the thread that reached one of the points. If none does, it
        raises `NotReached`, whose message says how the run ended and where each thread stands."""
        ended = self.run(until, **options)
        if ended.thread is None:
            wanted = " or ".join(str(p) for _, p in points_by_thread(until))
            raise NotReached(f"no thread reached {wanted}: {ended}\n{self.where()}")
        return ended.thread

    def _run_to(self, points: list[tuple[Union[list[tuple[int, int, int]], str], Point]], hold: Union[Hold, Iterable[Hold]] = (), only: Union[Hold, Iterable[Hold]] = (),
                *, max_steps: Optional[int], seconds: Optional[float] = None, policy: Union[Policy, str, None] = None, chaos: Optional[int] = None,
                past: Iterable[Thread] = (), hold_at: list[tuple[Union[list[tuple[int, int, int]], str], Point]] = [],
                when: Optional[Callable[[Thread], object]] = None, drift: list[int] = [], uses_up_time: bool = False) -> Ended:
        """`run`, with the points as `points_by_thread` gives them. The point where a thread of `past` stands now doesn't
        count until it has left it."""
        words = policy_words(policy, chaos)
        # A point of `until` comes first where a thread stands at one of each.
        asked, points = points, [*points, *hold_at]

        def is_for(who: tuple[int, int, int], n: int) -> bool:
            threads = points[n][0]
            if isinstance(threads, str):
                return fnmatch.fnmatchcase(self._native.thread_name(who) or "", threads)
            return not threads or who in threads
        stopped: list[Thread] = []
        hold = self._held(hold)
        named = [h for h in hold if isinstance(h, str) and is_pattern(h)]
        parts = {h for h in hold if isinstance(h, str)} - set(named)
        held, past = [t.who for t in hold if isinstance(t, Thread)], [t.who for t in past]
        alone = [t.who for t in self._only(only)]
        if max_steps is None:
            max_steps = NO_LIMIT
        steps, gone, tally = 0, 0.0, {}
        since = [self._native.clock(m)[0] for m in range(self._native.machines)]
        # What single steps woke.
        for act in list(self._attached.values()):
            act()
        while True:
            left = 0.0 if "time" in parts else seconds
            reason, who, reached, more, by_thread, went, diagnostics, calls = self._native.run(
                held, named, alone, [([] if isinstance(threads, str) else threads, p.words) for threads, p in points], words, max(max_steps - steps, 0), left, since, drift, uses_up_time,
                "network" not in parts, "disk" not in parts, past, self._profile._native if self._profile else None,
                self._file_watch.fails if self._file_watch else None)
            if self._file_watch:
                self._file_watch.notes(calls)
            steps, gone = steps + more, gone + went
            for t, n in by_thread:
                tally[t] = tally.get(t, 0) + n
            # Those that took steps have left where they stood.
            went = {t for t, _ in by_thread}
            past = [who for who in past if who not in went]
            # The backend knows no names: the thread may stand at another entry's point as well, or at none that is for it.
            if reason == "reached" and not is_for(who, reached):
                reached = next((n for n, (_, p) in enumerate(points) if is_for(who, n) and Thread(self, who).is_at(p)), None)
            # A point that `when` says no to is none: the thread goes past it.
            if reason == "reached" and (reached is None or when is not None and not when(Thread(self, who))):
                past.append(who)
                if steps < max_steps:
                    continue
                reason, who, reached = "limit", None, None
            if reason == "reached" and reached >= len(asked):
                stopped.append(Thread(self, who))
                held.append(who)
                if steps < max_steps:
                    continue
                reason, who, reached = "limit", None, None
            # A process that the script plays was woken: its part is played now, and the run goes on.
            if reason == "native call":
                if not self._plays(Thread(self, who)):
                    break
            else:
                act = self._attached.get(who[:2]) if reason == "scripted" else None
                if act is None:
                    break
                act()
            if steps >= max_steps:
                reason, who = "limit", None
                break
        thread = Thread(self, who) if who is not None and reason in ("reached", "native call") else None
        ended = Ended(reason, thread, points[reached][1] if reached is not None else None, steps,
                      [(Thread(self, t), n) for t, n in tally.items()], gone, diagnostics)
        ended.held = stopped
        if reason == "scripted":
            ended.woken = Thread(self, who).process
        elif asked and thread is None:
            ended.diagnostics += reasons(self, asked, [t.who for t in self.threads if t.who in held or alone and t.who not in alone
                                                        or any(fnmatch.fnmatchcase(t.name or "", n) for n in named)])
        return ended

    def _plays(self, thread: Thread) -> bool:
        """Performs the native method that the thread is in, by the script's function; false if it is in none, or in one
        that the script does by hand."""
        call = thread.native_call
        if call is None:
            return False
        return self._native_calls.play(self._libraries.get(thread.who[:2], []), call)

    def attach(self, process: Process, act: Callable[[], object], follow: Optional[Callable[[World], object]] = None) -> None:
        """The script plays this scripted process: every run calls `act` when the process has been woken from its wait
        (`ScriptedProcess.wait_on`), and then goes on. The process wakes by a step of its own, as soon as what it waits
        for is there and before any time goes by, so an answer that is due comes before a timer that would give up on
        it. `act` has to take what woke the process (accept the connection, read the bytes), or the process is woken
        for the same again at once. `determino.Server` is built on this.

        follow: called with each copy of the world (`World.copy`), to attach to the copy's process whatever plays it there,
            with a copy of the script's own state. Without it, a copy has the process as it is and nothing attached.

        A world with something attached cannot rewind (`undo`, `reverse_continue`), since the script's state would
        not go back with it: keep a copy and go on from that."""
        self._attached[process._id] = act
        if follow is not None:
            self._follows[process._id] = follow

    def _only(self, only: Union[Hold, Iterable[Hold]]) -> list[Thread]:
        """The threads that `only` names, by themselves, a name or a pattern."""
        threads = self.threads if any(isinstance(o, str) for o in several(only)) else []
        alone = []
        for o in several(only):
            found = [o] if isinstance(o, Thread) else [t for t in threads if isinstance(o, str) and fnmatch.fnmatchcase(t.name or "", o)]
            if not found:
                raise ValueError(f"only={o!r}: expected a live thread, or its name")
            alone += found
        return alone

    def _held(self, hold: Union[Hold, Iterable[Hold]]) -> list[Hold]:
        """What to hold, with each name replaced by the live threads that have it. A pattern stays."""
        held: list[Hold] = []
        threads: Optional[list[Thread]] = None
        for h in several(hold):
            if isinstance(h, Point):
                raise ValueError(f"{h}: expected a thread name or pattern, not a point")
            if not isinstance(h, str) or h in ("disk", "network", "time") or is_pattern(h):
                held.append(h)
                continue
            threads = self.threads if threads is None else threads
            named = [t for t in threads if t.name == h]
            if not named:
                names = ", ".join(sorted({t.name for t in threads if t.name}))
                raise ValueError(f"{h}: expected a thread, \"disk\", \"network\", \"time\", or the name of a live thread ({names}); "
                                 f"a pattern such as {h + '*'!r} also holds threads that start later")
            held.extend(named)
        return held

    def advance_time(self, seconds: float, hold: Union[Hold, Iterable[Hold]] = (), *, drift: Mapping[Machine, float] = {},
                     max_steps: Optional[int] = 1_000_000_000) -> Ended:
        """Lets this much time go by on all machines, and runs the program meanwhile. Time stops at each event on the way
        (`pending_events`): threads run as in `run`, and time goes on when nothing else can happen. At the end, the clocks of all
        machines have advanced by this much, unless the run ended early: see `Ended.reason`. Where a machine has a `pace`, the
        run ends as `time` if one of its threads was still running.

        drift: machines whose clocks run fast meanwhile, each by how many parts per million, or slow if negative:
            `{server: 100}` gains 8.64 seconds a day. It holds for this call only."""
        for machine, ppm in drift.items():
            if not -1_000_000 < ppm <= 1_000_000:
                raise ValueError(f"drift of {machine}: {ppm}: expected parts per million, above -1,000,000 and up to 1,000,000")
        rates = {m.number: round(ppm * 1000) for m, ppm in drift.items()}
        ended = self._run_to([], hold, max_steps=max_steps, seconds=seconds, uses_up_time=True,
                             drift=[rates.get(m, 0) for m in range(self._native.machines)])
        if ended.reason in ("idle", "time"):
            ended.seconds = seconds
        return ended

    def pending_events(self) -> list[PendingEvent]:
        """Everything that waits for a clock, the next first: waits, sleeps and delayed calls of threads, data on its way over a link
        with latency or limited bandwidth, and the system's own timeouts. What is due already isn't included: `possible_steps` has
        that. Each machine has its own clocks, so one that is moved alone changes only what waits for it."""
        machines = self.machines
        return [PendingEvent(machines[m], n / 1e9, kind, None if who is None else Thread(self, who), said)
                for m, n, kind, who, said in self._native.pending()]

    def advance_to_next_event(self) -> Optional[PendingEvent]:
        """Moves the clocks of all machines forward by the same time, to when the first of `pending_events` is due, and returns that
        event; None if nothing is pending. No thread runs, and nothing happens by itself: the event can happen from now on, by
        `run` or `step`. Run what can go already before this, as `run(hold="time")` does, or its next wait isn't known yet:

            while "done" not in machine.console:
                print(world.advance_to_next_event())
                world.run(hold="time")

        In a JVM something is always pending, as a thread of the JDK wakes every minute."""
        pending = self.pending_events()
        for step in self._native.ticks_to_next():
            self.step(step)
        return pending[0] if pending else None

    def where(self) -> str:
        """One line for each live thread: its name, whether it can go or what it waits for, and its innermost two calls
        outside the JDK. Print it after a run to see where everything stands."""
        waits = {w.thread.who: w for w in self.thread_states()}
        lines = []
        for t in self.threads:
            w = waits.get(t.who)
            state = "can go" if t.can_go else (w.state.lower().replace("_", " ") if w else "waits")
            if w and w.on:
                state += f" for {w.on}" + (f", held by {w.owner.name or w.owner._step_id}" if w.owner else "")
            own = [c for c in t.calls if c.class_name]
            calls = [c for c in own if not c.class_name.startswith(("java.", "jdk.", "sun."))][:2] or own[:1]
            at = " < ".join(f"{c.class_name}.{c.method}" + (f":{c.line}" if c.line is not None else "") for c in calls)
            name = t.name or t._step_id
            if self._native.is_scripted(t.who[:2]):
                # A process that a script drives has no program to be anywhere in.
                name, state = (t.process.command or [name])[0], "scripted" + ("" if t.can_go else ", waits")
            lines.append(f"{name}: {state}" + (f"; in {at}" if at else ""))
        return "\n".join(lines)

    @property
    def policy(self) -> Policy:
        """What runs of this world do wherever the script leaves a choice, unless they are given a policy of their own. Set it to a
        `Policy`, or to its text: `world.policy = "quantum=100 network=delayed"`. It also applies to `Thread.next_line` and the like where
        other threads run, goes with a copy, and is saved with the world. It isn't part of the world's state."""
        return Policy.parse(self._native.policy())

    @policy.setter
    def policy(self, policy: Union[Policy, str]) -> None:
        self._native.set_policy(str(policy))

    @property
    def history(self) -> bool:
        """Whether actions from now on are recorded so you can go back over them. Off initially. Script changes made outside
        steps and runs can be gone back over, but not into.

        With a host-passthrough machine (`java(..., os="host-passthrough")`), inputs from the host are recorded too. That world cannot go back itself, but
        a copy of it can while the real one continues. In the copy, `run` and `step` replay what was done to the end, following
        the original thread order."""
        return self._native.history

    @history.setter
    def history(self, on: bool) -> None:
        self._native.history = on

    def reverse_continue(self, *points: object) -> Optional[Thread]:
        """Rewinds to the last time before now that a thread stood at one of the points (as `run` takes them), returning that
        thread: `world.reverse_continue("store Box.ready")` rewinds to before the last write of it. Returns None if none occurred since
        history began, leaving the world as it was. Takes about as long as what was done since took."""
        return self._travel_to(points, False)

    def replay_continue(self, *points: object) -> Optional[Thread]:
        """Replays forward through rewound history to the next time a thread stands at one of the points, or to the end if None.
        Performing any other action replaces what was still to come."""
        return self._travel_to(points, True)

    def reverse_steps(self, steps: int) -> None:
        """Rewinds by this many steps of all threads together, or to the beginning of history."""
        self._travel_by(steps, False)

    def replay_steps(self, steps: int) -> None:
        """Replays this many steps forward through rewound history, or to its end."""
        self._travel_by(steps, True)

    def _travel_by(self, steps: int, forward: bool) -> None:
        self._require_no_script()
        self._require_history()
        if steps < 0:
            raise ValueError("step count cannot be negative")
        self._native.goes_by(steps, forward)

    def _travel_to(self, points: tuple, forward: bool) -> Optional[Thread]:
        self._require_no_script()
        self._require_history()
        until = points[0] if len(points) == 1 else points
        points_of = self._by_thread(until)
        for name in (t for t, _ in points_of if isinstance(t, str)):
            raise ValueError(f"{name}: expected the name of a live thread")
        found = self._native.goes_to([(threads, p.words) for threads, p in points_of], forward)
        return Thread(self, found[0]) if found else None

    def bookmark(self, name: str, note: str = "", thread: Optional[Thread] = None) -> None:
        """Names the current moment of the history, to return to with `go_to_bookmark`. `World.save` saves the bookmarks with the
        history, so a saved run can point whoever loads it to what matters:

            world.bookmark("lost", "bob overwrites ann's deposit", jvm.thread("bob"))
            world.save("till.world")

        A bookmark of the same name is replaced. One that is ahead of the current moment is dropped when something else is done
        from here, together with the rest of the history that is ahead."""
        self._require_history()
        self._native.bookmark(name, note, thread.who if thread else None)

    @property
    def bookmarks(self) -> list[Bookmark]:
        """The bookmarks in the order of the history, including those ahead of the current moment."""
        return [Bookmark(name, step, note, Thread(self, who) if who else None)
                for name, step, note, who in self._native.bookmarks()]

    def go_to_bookmark(self, name: str) -> Bookmark:
        """Rewinds or replays to a bookmark, and returns it."""
        self._require_no_script()
        self._require_history()
        found = {b.name: b for b in self.bookmarks}
        if not self._native.go_to_bookmark(name):
            raise ValueError(f"no bookmark named {name}{near(name, found)}")
        return found[name]

    def delete_bookmark(self, name: str) -> bool:
        """Removes a bookmark. Returns False if there is none of this name."""
        return self._native.delete_bookmark(name)

    def undo(self) -> bool:
        """Rewinds to before the last run, change, or sequence of single steps. Returns False if there is nothing to undo."""
        self._require_no_script()
        self._require_history()
        return self._native.undo()

    def redo(self) -> bool:
        """Replays forward past the last undone run, change, or sequence of steps. Returns False if there is nothing to redo."""
        self._require_no_script()
        self._require_history()
        return self._native.redo()

    def script(self) -> list[str]:
        """Returns a script of everything done since history began up to now, one line per action: a step in its own form,
        `run 1200 hold 0/0/2` for a run of that many steps, or `changed` for something else, such as putting a file on a disk."""
        self._require_history()
        return self._native.script()

    def replay(self, script: Iterable[str]) -> None:
        """Executes the lines of a script on a world matching the one it began with. Raises ValueError if a line cannot run here,
        after applying all lines before it."""
        self._native.follow(list(script))

    def _require_no_script(self) -> None:
        if self._attached or self._libraries:
            raise ValueError("a world with a scripted process or native library cannot rewind: copy the world (World.copy) and continue from the copy")

    def _require_history(self) -> None:
        if not self._native.history:
            raise ValueError("no history recorded: set world.history = True before the steps you want to rewind")

    def possible_steps(self) -> list[str]:
        """Lists everything that can happen next, in the form `step` accepts."""
        return self._native.can()

    def stop_reason(self) -> Rest:
        """Says why nothing goes on, or that something does: after a run that ended with `idle`, whether the program is
        over, deadlocked, waits for time, or waits for something that nothing brings. Threads that a run held count as
        able to go."""
        kind, threads, steps = self._native.rest()
        return Rest(kind, [Thread(self, who) for who in threads], steps, self._native.rest_shown().rstrip("\n"))

    def thread_states(self) -> list[Waits]:
        """Lists each live thread of the world's JVMs with its state and what it waits for. A thread that has returned from
        `main` and waits for the others to end (`Thread.ends_jvm`) is RUNNABLE, as a thread dump of a JVM has it."""
        return [Waits(Thread(self, who), state, on, Thread(self, owner) if owner else None)
                for who, state, on, owner in self._native.waits()]

    def leaked_threads(self) -> list[Thread]:
        """Lists the threads that nothing can wake: they wait, without a time limit, for an object that no other thread can reach, such
        as a future that the program lost. `stop_reason()` shows the object of each. Only an interrupt can still wake one, if the
        program kept its `Thread` object."""
        return [Thread(self, who) for who, _ in self._native.leaked_threads()]

    def monitors(self) -> list[MonitorState]:
        """The monitors (`synchronized`) that a thread owns, is blocked entering, or waits on. For locks of `java.util.concurrent`,
        see `thread_states`."""
        def each(all: list) -> list[Thread]:
            return [Thread(self, who) for who in all]
        return [MonitorState(self._process(*of), on, Thread(self, owner) if owner else None, virtual, count, each(blocked), each(waiting))
                for of, on, owner, virtual, count, blocked, waiting in self._native.monitors()]

    def step(self, step: str) -> None:
        if not self._native.step(step):
            about = self._native.describe(step)
            raise ValueError(f"cannot happen now: {about if len(about) <= 200 else about[:200] + '...'}")

    def disconnect(self, a: Machine, b: Machine) -> None:
        """Drops all network traffic between two machines in both directions. For one way only, use `step("cut 0/1")` (from
        machine 0 to 1)."""
        # One of the two may be cut already.
        self._native.step(f"cut {a.number}/{b.number}")
        self._native.step(f"cut {b.number}/{a.number}")

    def reconnect(self, a: Machine, b: Machine) -> None:
        self._native.step(f"mend {a.number}/{b.number}")
        self._native.step(f"mend {b.number}/{a.number}")

    def set_latency(self, a: Machine, b: Machine, seconds: float) -> None:
        """Sets how long traffic between two machines takes in each direction from now on; 0 removes the latency. What is
        already in transit keeps the latency it was sent with. For one direction only, use `step("latency 0/1/50000000")`: 50 milliseconds
        from machine 0 to 1."""
        if seconds < 0:
            raise ValueError("latency cannot be negative")
        for one, other in ((a, b), (b, a)):
            self.step(f"latency {one.number}/{other.number}/{round(seconds * 1e9)}")

    def set_bandwidth(self, a: Machine, b: Machine, bytes_per_second: Optional[int]) -> None:
        """Limits how many bytes per second the link between two machines carries in each direction from now on; `None` removes the
        limit. Data waits until the link has sent what was written before it, by any connection, and then takes the link's latency.
        Headers do not count. For one direction only, use `step("bandwidth 0/1/125000")`: 1 Mbit/s from machine 0 to 1."""
        if bytes_per_second is not None and bytes_per_second <= 0:
            raise ValueError("bandwidth must be positive; None removes the limit")
        for one, other in ((a, b), (b, a)):
            self.step(f"bandwidth {one.number}/{other.number}/{bytes_per_second or 0}")

    def inject_datagram(self, data: Union[bytes, str], sender: tuple[str, int], receiver: tuple[str, int]) -> None:
        """Injects a datagram that no program sent, with any sender address (a spoofed datagram). It arrives by a network step,
        like any other. Injecting the data and addresses of an earlier datagram resends it, at any later time.

        sender, receiver: an IPv4 address and a port, such as `(machine.address, 7800)`. The receiver is a machine or a group (multicast);
        the sender need not exist."""
        self._native.inject_datagram(tuple(sender), tuple(receiver), data.encode() if isinstance(data, str) else bytes(data))

    def set_addresses(self, name: str, addresses: Iterable[Union[str, Machine]]) -> None:
        """Sets what a host name resolves to on every machine from now on: addresses such as `"10.0.0.9"` or `"fd00::9"`, or machines (their
        IPv4 address), in the order a lookup returns them. An empty list makes the name unknown. Without this, a machine's
        name resolves to its addresses. A machine always finds itself under its own name, and Java caches lookups for 30 seconds of machine time."""
        self._native.set_addresses(name, [a if isinstance(a, str) else a.address for a in addresses])

    def describe(self, step: str) -> str:
        return self._native.describe(step)

    def state(self, path: str = "", depth: int = 2, limit: Optional[int] = 100) -> object:
        """Returns the world's own state at a path, as dicts, lists, numbers and strings: every field of every part, by its name
        in determino's code. The path's parts are keys and indexes separated by `/`, as in `machines/0/processes/0/threads`,
        and the empty path is the world itself.

        What lies deeper than `depth` levels is `{"...": "12 entries"}` or `{"...": "4096 bytes"}`, so a heap or a file's
        contents never come whole. Of a list or a map with more than `limit` entries the first come, as
        `{"...": "5000 entries", "first": [...]}`; with `limit=None` all of them do. A last part such as `200..300` gives those
        elements. A path that leads nowhere raises ValueError, which names the keys at the place where it went wrong.
        `Machine.look` gives the same parts as text for reading."""
        return json.loads(self._native.state(path, depth, 2**63 if limit is None else limit))

    @property
    def lossy(self) -> bool:
        """Whether a network packet can be lost."""
        return self._native.lossy

    @lossy.setter
    def lossy(self, lossy: bool) -> None:
        self._native.lossy = lossy

    def copy(self) -> World:
        world = World()
        world._native = self._native.copy()
        world._file_watch = self._file_watch.copy(world) if self._file_watch else None
        # A script that plays a process of this world plays the copy's as well, if it said how (`attach`).
        for follow in list(self._follows.values()):
            follow(world)
        world._native_calls = self._native_calls.copy()
        world._libraries = {process: list(libraries) for process, libraries in self._libraries.items()}
        return world

    def changes_since(self, before: World) -> dict:
        """Returns what differs from an earlier copy of this world (`World.copy`), found by comparing the two:

        - `cells`: values in memory that changed, each with `of` (machine, process), `at`, `size`, `name` (as
          `Till.balance`), `before` and `after` as numbers, and `before_shown` and `after_shown` as text by the kind of
          the value: `3`, `true`, `null`, `"closed"` or `shop.Till@179784`. At most 1000 are named; `cells_in_all` counts
          them all.
        - `created`: objects that are new, each with `of`, `at` and `name` (as `shop.Till@179784`); `created_in_all` counts them.
        - `threads`: a pair for each thread that began, ended or went on: the thread (machine, process, thread), and
          `"Began"`, `"Ended"` or `{"Went": [from, to]}` with the two places as `shop.Till.pay:15`.
        - `console`: a pair for each machine that printed: its number, and the text.
        - `monitors`, `files` and `sockets`: what is owned, stored and connected differently. Each has `machine`, `name`,
          `before` and `after` (None: not owned, or no such file or socket), and `shown` as text. A monitor has `owner` and
          `entry_count`; a file `kind`, `size`, `mode`, `dirty_pages` and `is_durable`; a socket `state`, `recv_buffered`, `send_pending`,
          `accept_queue` and `fin_received`.

        A store that still waits in a thread's store buffer isn't in memory, and so isn't a change yet."""
        return json.loads(self._native.changes_since(before._native)[0])

    def changes_shown(self, before: World) -> str:
        """Returns `changes_since` as lines of text, such as `shop.Till@489832.balance = 3 (was 0)`."""
        return self._native.changes_since(before._native)[1]

    def observe(self, on: bool = True) -> None:
        """Notes from now on, for each step, who stored to which address and which objects it made, so that `last_writer` and
        `allocation_site` can answer. The notes lie beside the world: an observed world takes the same steps as one that isn't, and
        compares equal to it. It runs a little slower, because each store and each new object is noted."""
        self._native.observe(on)

    @property
    def observed(self) -> bool:
        return self._native.is_observed()

    def last_writer(self, machine: Machine, address: int, process: int = 0) -> Optional[dict]:
        """Returns who last stored to the value at an address, if the world was observed then: `thread` (machine,
        process, thread), `step` (the world's step count) and `shown`, such as
        `0/0/1 "other" at shop.Till.pay:15, step 350102`. `thread` is None if no step of the program did it, but `change` in a script
        or `set` in the debugger. `Process.address_of` gives the address of a field or an element,
        and `changes_since` gives that of each value that changed."""
        return self._origin(machine, address, process, False)

    def traffic(self, port: Optional[int] = None) -> list[Traffic]:
        """Returns what threads read from TCP connections and wrote to them while the world was observed (`observe`), in
        the order of the steps. Each entry is one read or write of one thread: `print(*world.traffic(), sep="\\n")`.

        port: only connections with this port at either end."""
        return self._traffic(self._native, port)

    @staticmethod
    def _traffic(native, port: Optional[int]) -> list[Traffic]:
        all = [Traffic(*t) for t in native.traffic()]
        return [t for t in all if port is None or str(port) in (t.local.rpartition(":")[2], t.remote.rpartition(":")[2])]

    def sockets(self) -> Sockets:
        """Lists the sockets of all machines with their buffers and the threads and selectors that use them (`SocketState`).
        `print(world.sockets())` shows which side of a connection is stuck: a receive buffer that no thread or selector reads,
        a write that waits for a full receive buffer, or two ends that are both blocked in a read."""
        return Sockets(SocketState(self, *s) for s in self._native.sockets())

    def in_flight(self) -> list[InFlight]:
        """Lists what was sent and has not arrived (`InFlight`): for each connection the bytes and flags that one end has sent, and
        the datagrams in the order they were sent."""
        return [InFlight(*of[:5], None if of[5] is None else of[5] / 1e9, *of[6:]) for of in self._native.in_flight()]

    def network_summary(self) -> NetworkSummary:
        """Returns what became of all data that was sent while the world was observed (`observe`): for each connection the
        bytes written, read, buffered, in flight, and dropped, and the datagrams that failed, were resent, or were not
        delivered. Observe the world from the start. Connections with the same addresses and ports count as one."""
        return NetworkSummary(self)

    def detect_races(self, on: bool = True, *, package: Union[str, Iterable[str]] = (), include_potential: bool = False,
                     exclusive_calls: Union[str, Iterable[Union[str, tuple[str, ...]]]] = ()) -> None:
        """Looks for data races from now on; `races` returns them. Like the notes of `observe`, what it keeps lies beside the
        world. The world takes the same steps as another, several times more slowly.

        package: a package or class, or several, such as `"org.example.cache"`. Only accesses by its methods and accesses to its
            objects are noted, so races between two other places are not found. All locks and volatile accesses still order
            the threads. Without it, a note of some 300 bytes is kept for each field and array element that the program has
            touched and can still reach: use it for large programs.
        include_potential: also look for pairs that only the order in which a lock was taken put in order (`potential_races`).
        exclusive_calls: methods that only one thread at a time may call on an object, such as `"org.example.Ring.poll"` of a queue for one
            consumer, or classes, for all their methods. Two calls on one object that nothing orders are a race too, even if every
            field is volatile. A subclass's and an implementation's methods count as well. Methods in a tuple exclude one another:
            `("org.example.Ring.poll", "org.example.Ring.clear")`."""
        groups = [exclusive_calls] if isinstance(exclusive_calls, str) else list(exclusive_calls)
        self._native.detect_races(on, [package] if isinstance(package, str) else list(package), on and include_potential,
                                  [[g] if isinstance(g, str) else list(g) for g in groups] if on else [])

    def report(self, name: str, **options: Any) -> dict[str, Any]:
        """Returns what a debugger shows of the whole history, as plain data (dictionaries, lists, numbers and strings) that can be written
        as JSON. It is the same in each language, and [its fields are listed here](reports.md).

            for finding in world.report("findings", kinds=["data-race", "lost-update"])["findings"]:
                print(finding["kind"], finding["subject"], *(a["location"] for a in finding["accesses"]))

        name: findings, timeline, profile, or snapshot.
        options: kinds (a list) and calls (pairs of methods) for findings; every for profile; places (a list) for snapshot.

        Except for a snapshot, the history is replayed once, and the world stays as it is. Findings can also come from the world of an `analyze` in parts."""
        return json.loads(self._native.report(name, json.dumps(options)))

    def access_log(self, *places: Union[Point, str]) -> list[LoggedAccess]:
        """Returns every load and store of a value since the history began, in order: which thread, at which line, what it loaded or
        stored, and whether a load gave an older value than the last store's.

            print(*world.access_log("Till.balance"), sep="\\n")

        The world needs a history (`world.history = True` before the first run). The history is replayed with the log on, and the
        world stays as it is, so a call takes about as long as the runs did. What scripted processes and changes by the script
        did is not listed.

        places: fields as in points: `"Till.balance"` for each object of the class, `"Till@179784.balance"` for one,
            `"load Till.balance"` or `"store Till.balance"` for one kind, `"int[]"` for the elements of arrays.

        Loads and stores that an intrinsic does in one step with others, such as those of `System.arraycopy`, are not listed."""
        return [LoggedAccess(name, Access(*access), *rest)
                for name, access, *rest in self._native.access_log([as_place(p).words for p in places])]

    def stale_loads(self) -> list[StaleLoad]:
        """Returns the loads since the history began that returned an older value than another thread had already stored, in order.
        Such a load is possible with every `memory` but `"plain"`: the store is still in a store buffer, or an ARM, RISC-V or POWER
        processor loaded early.

            world.history = True
            world.run(chaos=7)
            print(*world.stale_loads(), sep="\\n")

        It answers which field a failed run read too early; `access_log` then lists all accesses to that field. A stale load is not an
        error in itself. Loads at the same place that missed a store at the same place count as one entry. What the JDK's concurrent
        classes load for themselves is not listed, but the values of `AtomicInteger` and similar classes are.

        The world needs a history (`world.history = True` before the first run), which is replayed; the world stays as it is."""
        if not self._is_analyzed:
            self._require_history()
        return [StaleLoad(name, Access(*load), loaded or "", Access(*store), stored or "", times)
                for name, load, loaded, store, stored, times in self._native.stale_loads()]

    def unpaired_calls(self, acquire: str, release: str) -> list[UnpairedCall]:
        """Lists the calls of a method that should be followed by a call of another and are not, such as a connection that is borrowed
        from a pool and never given back, and the calls of the other that come once too often:

            for call in world.unpaired_calls("shop.Pool.borrow", "shop.Pool.giveBack"):
                print(call)

        acquire: the method that acquires something: `Class.method`, or with a descriptor for one of several.
        release: the method that releases it.

        The calls belong together by the object that `acquire` returned: `release` is called on it or has it as an argument. If `acquire`
        returns no object, it is the one that `acquire` was called on, as for a semaphore. A call of `acquire` that returns null or
        false, or throws an exception, acquires nothing.

        What a thread still uses is listed too, so look at the end of the run. The world needs a history (`world.history = True` before
        the first run), which is replayed; the world stays as it is. If no call of `acquire` returned, it raises `DeterminoError`."""
        self._require_history()
        return [UnpairedCall(name, Access(*call), is_release, earlier and Access(*earlier))
                for name, call, is_release, earlier in self._native.unpaired_calls(acquire, release)]

    def unsynced_outputs(self) -> list[UnsyncedOutput]:
        """Lists the output of threads that had changed a file before, when a power failure would still have undone that change. If the
        output says that something is saved, such as a reply to a client, it says so too early: the program has to call
        `FileChannel.force` first, also for the directory of a new file.

        Whether the output says anything about the file is for the reader to judge: a log message after a write to a cache is listed too.
        Only what one thread does itself is compared, not what it asks another thread to write. Output is what the program sends over a
        socket or writes to the console.

        The machine needs a file system with rules for power failures (`disk="ext4"`); without them every write is durable at
        once. The world needs a history (`world.history = True` before the first run), which is replayed; the world stays as it is."""
        if not self._is_analyzed:
            self._require_history()
        return [UnsyncedOutput(path, Access(*write), to, Access(*output), times)
                for path, write, to, output, times in self._native.unsynced_outputs()]

    def missed_notifications(self, *, include_jdk: bool = False) -> list[MissedNotification]:
        """Lists the threads that wait for a notification that was already sent: the last `notify`, `notifyAll` or `signal` of the monitor
        came when no thread was waiting, and nothing records it for a thread that waits later. Usually the program does not check its
        condition before it waits, or checks it outside the lock.

        Covered are `Object.wait` and `Condition.await` without a time limit. An `unpark` is not lost: the next `park` returns at once.
        A thread is not listed if a later notification reached a waiting thread. Whether the thread should have had the notification is
        for the reader to judge.

        A run that ends with such a thread says so itself for `notify` and `notifyAll`. For `signal`, and for this list, the world needs
        a history (`world.history = True` before the first run), which is replayed; the world stays as it is.

        include_jdk: also threads that wait inside a class of the JDK, such as a worker at an empty queue."""
        if not self._is_analyzed:
            self._require_history()
        return [MissedNotification(Thread(self, who), on, location, Access(*by))
                for who, _, on, location, _, by in self._native.missed_notifications(include_jdk)]

    def lock_order_inversions(self, *, include_guarded: bool = False) -> list[LockOrderInversion]:
        """Lists the lock order inversions of the run: threads that acquire the same locks in different orders. If each thread gets its
        first lock before another gets its second, they deadlock. This finds them in a run that did not deadlock:

            world.history = True
            world.run()
            print(*world.lock_order_inversions(), sep="\\n")

        Covered are monitors (`synchronized`), `ReentrantLock`, and the write lock of `ReentrantReadWriteLock`. A lock acquired with
        `tryLock` counts as held, but no thread waits for it forever, so it is never the second one. Threads that cannot run at the
        same time, because one starts after the other was joined, are left out. Other means that keep threads apart, such as a queue or a latch,
        are not considered: an inversion is a potential deadlock, not a certain one.

        The world needs a history (`world.history = True` before the first run), which is replayed; the world stays as it is.

        include_guarded: also inversions that cannot deadlock because the threads hold a common lock around both."""
        if not self._is_analyzed:
            self._require_history()
        def taken(words: tuple) -> LockAcquisition:
            lock, access, stack = words
            return LockAcquisition(lock, Access(*access), stack)
        return [LockOrderInversion([NestedAcquisition(taken(held), taken(acquired)) for held, acquired in all], guard, times)
                for all, guard, times in self._native.lock_order_inversions() if include_guarded or guard is None]

    def leaked_files(self, *, include_reachable: bool = False, include_jdk: bool = False) -> list[LeakedFile]:
        """Lists the files, sockets, selectors, and pipes that the program can no longer close: they are open, and nothing that a thread or
        a static field can reach has the object. Each entry has the stack that opened it:

            world.history = True
            world.run()
            print(*world.leaked_files(), sep="\\n")

        After a process has ended, the entries are what was open at its end. A `Cleaner` of the JDK may close such a file at a later
        garbage collection, but until then it counts against the limit of open files.

        The world needs a history (`world.history = True` before the first run), which is replayed; the world stays as it is.

        include_reachable: also what the program could still close, such as a log file in a static field.
        include_jdk: also what the JDK opened for itself, such as the jars of the class path."""
        if not self._is_analyzed:
            self._require_history()
        return [LeakedFile(kind, name, Access(*opened), stack, of, descriptor, *flags)
                for of, descriptor, kind, name, opened, stack, flags in self._native.leaked_files()
                if (include_reachable or not flags[1]) and (include_jdk or not flags[2])]

    def history_profile(self, every: int = 1009) -> Profile:
        """Returns the profile of everything that happened since the history began, including single steps:

            world.history = True
            world.run()
            print(world.history_profile())

        The history is replayed, which takes as long as the run did, and the world stays as it is. Samples one of every `every`
        steps. See `profile`."""
        self._require_history()
        return Profile(_native=self._native.history_profile(every))

    def timeline(self, width: int = 100) -> Timeline:
        """Returns when each thread ran since the history began, and what state it was in otherwise. Printed, it is a chart with one
        line for each thread:

            world.history = True
            world.run()
            print(world.timeline())

        For example, a thread that waits for a lock through most of a run, or two threads that never run at the same time, are seen at
        a glance. The history is replayed, and the world stays as it is.

        width: how many characters wide the chart is.

        In a long history, the time at which another thread changed a state is rounded, by at most 1/5000 of its steps."""
        self._require_history()
        return timeline(self, width)

    def analyze(self, *, races: bool = False, potential_races: bool = False, stale_loads: bool = False, leaked_files: bool = False, lock_order_inversions: bool = False, missed_notifications: bool = False, unsynced_outputs: bool = False,
                origins: bool = False, access_log: Iterable[Union[Point, str]] = ()) -> Analysis:
        """Starts a replay of the history up to now that records what is asked for, in parts. A long replay can then show its
        progress or be abandoned, and one replay serves several questions:

            analysis = world.analyze(races=True, stale_loads=True)
            while not analysis.advance(1_000_000):
                print(f"{analysis.steps:,} of {analysis.total_steps:,} steps")
            print(*analysis.world.races(), sep="\\n")

        What happens to this world in the meantime does not change the result. The world needs a history (`world.history = True`
        before the first run).

        races: for `races` and `lost_updates`, limited as in `detect_races` if that was called on this world.
        potential_races: for `potential_races`, and all that `races` records.
        stale_loads: for `stale_loads`.
        leaked_files: for `leaked_files`.
        lock_order_inversions: for `lock_order_inversions`.
        missed_notifications: for `missed_notifications`.
        unsynced_outputs: for `unsynced_outputs`.
        origins: for `last_writer` and `allocation_site`.
        access_log: the places for `access_log`."""
        places = [as_place(p).words for p in ([access_log] if isinstance(access_log, (str, Point)) else access_log)]
        named = {"races": races, "potential races": potential_races, "stale loads": stale_loads, "leaked files": leaked_files, "lock order inversions": lock_order_inversions,
                 "missed notifications": missed_notifications, "unsynced outputs": unsynced_outputs, "origins": origins}
        names = [name for name, is_wanted in named.items() if is_wanted]
        if not names and not places:
            raise ValueError("name what to analyze: races, potential_races, stale_loads, leaked_files, lock_order_inversions, missed_notifications, unsynced_outputs, origins or access_log")
        return Analysis(self._native.analyze(names, places))

    def happens_before(self, first: Access, second: Access) -> Optional[HappensBeforeChain]:
        """Returns what orders two accesses of the runs so far: the locks, volatile accesses, compare-and-swaps and thread starts by
        which the second thread came after the first access, as a `HappensBeforeChain`. It explains why `races` does not list the two. None if
        nothing orders them: then they can be a data race.

            log = world.access_log("Till.balance")
            print(world.happens_before(log[0].access, log[3].access))

        The world needs a history (`world.history = True` before the first run), which is replayed, as for `access_log`.

        first, second: two accesses (`Access`) of this world, from `access_log`, `races` or `lost_updates`, in either order. They can
            be accesses to two different values."""
        return happens_before(self, first, second)

    def races(self, package: Optional[str] = None) -> list[Race]:
        """Returns the data races of the runs since `detect_races`: pairs of accesses to one field or array element, from two
        threads, at least one of them a store and at least one of them plain, that the Java memory model leaves unordered.
        Monitors, volatile accesses, `VarHandle` modes, compare-and-swaps, and `Thread.start` order accesses. It does not matter
        which of the two came first in this run, but only accesses that the run made are compared, so another schedule can
        show other races. Each pair of places in the code is listed once: `print(*world.races(), sep="\\n")`.

        A final field is listed only if the other thread read it before its object's constructor was over.

        Left out: races that lie within `java.lang`, `java.util.concurrent`, and the JDK's internal classes on both sides, which
        are benign by design, such as the hash that `String` caches. A read that is checked afterwards, as an optimistic read of a
        `StampedLock`, is listed, and virtual threads on one carrier count as one thread.
        package: only races whose value, or one of whose two places with its caller, lies in this package or below it, such as
            `"org.example.queue"`, or in this class: what a large program's libraries race about among themselves is left out."""
        races = [Race(name, Access(*first), Access(*second), times) for name, (first, second), times in self._native.races(False)]
        return races if package is None else [r for r in races if in_package(package, r.name, r.first.location, r.second.location)]

    def potential_races(self, package: Optional[str] = None) -> list[Race]:
        """Returns the pairs of accesses that would be data races if a lock had been taken in another order. Needs
        `detect_races(include_potential=True)`.

            first                            second
            count = 1                        synchronized (log) { ... }
            synchronized (log) { ... }       print(count)

        If `first` has the lock first, its store happens before the other thread's load, and `races` rightly doesn't list the
        pair. But the lock guards neither access, and the next run can take it the other way round. `happens_before` shows the lock,
        and `try_race` tries the other order.

        The locks are monitors and `ReentrantLock`s; the loading of a class counts as well. Not listed are pairs that one lock guards,
        and pairs where the lock hands something over: the two threads used the same value within it, at least one to store, such
        as `ready = true` or a queue. A thread can still wait for the other in a way that this doesn't see, so check each pair.
        package: as for `races`."""
        races = [Race(name, Access(*first), Access(*second), times) for name, (first, second), times in self._native.races(True)]
        return races if package is None else [r for r in races if in_package(package, r.name, r.first.location, r.second.location)]

    def lost_updates(self, package: Optional[str] = None) -> list[LostUpdate]:
        """Returns the updates that can be lost, from the runs since `detect_races`: a thread loads a value and later stores to
        it, and another thread can store in between, because no lock is held from the load to the store. `count++` on a volatile
        field is one, and so is a balance read by one `synchronized` method and written by another. None of these accesses is a
        data race, so `races` does not list them.

        Considered are values whose accesses are all volatile (or `VarHandle` modes, or an `AtomicInteger`), or all under one
        monitor or `ReentrantLock`. A compare-and-swap checks the value itself and is not listed as the store. Each pair of places in the
        code is listed once. A lost update is possible, not certain: the stored value may have nothing to do with the loaded
        one, or something else may keep the other thread away, such as a queue that hands the object from one thread to the
        next. To check, hold the thread at `store.location` and let the other one run, or use `try_race`.
        package: only updates whose value or one of whose places lies in this package or below it, as for `races`."""
        updates = [LostUpdate(name, *(Access(*a) for a in all)) for name, all in self._native.lost_updates()]
        return updates if package is None else [
            u for u in updates if in_package(package, u.name, u.load.location, u.store.location, u.other.location)]

    def races_report(self, package: Optional[str] = None) -> str:
        """The races and the updates that can be lost since `detect_races`, as text: one line for each field and pair of places,
        with how often, the most frequent last; objects of one class count as one field. Threads that ended with an exception are named at the end,
        as a program that stopped early has few races to show. For a first look at a large program:

            world.detect_races(); world.run(); print(world.races_report("org.example"))

        package: as for `races`."""
        return races_report(self.races(package), self.lost_updates(package), uncaught(self))

    def try_race(self, race: Union[Race, LostUpdate], outcome: Callable[[World], object], *, max_steps: Optional[int] = 1_000_000_000) -> TriedRace:
        """Runs a copy of this world for each other order of the two accesses of a race or a lost update, and lists what the
        program came to. It tells whether an entry of `races` or `lost_updates` does harm:

            watched = world.copy()
            watched.detect_races()
            watched.run()
            for race in watched.races() + watched.lost_updates():
                print(world.try_race(race, lambda world: (world.run(), world.machines[0].console)[1]))

        In each run, one thread is held right before its access, and the others go on: until one has done the other access, or
        until they all wait. Then `outcome` runs the rest. A handful of runs, so no search: a race that does harm only
        together with a second one isn't shown.

        The watched run can also be one that you directed, with `hold`, `only`, or points to stop at. Then set `history` on the
        world before it, and call `try_race` on the world that ran: it goes back to the access.

            world.detect_races(); world.history = True
            world.run(only=[first]); world.run(only=[second]); world.run()
            for race in world.races():
                print(world.try_race(race, outcome))

        race: an entry from a plain `run()` of a copy of this world, or from any run of this world itself while it recorded its
            `history`. For another run, `TriedOrder.unreached` says so.
        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too, so it can
            assert. It must depend only on its world, and is called once without holding a thread first. `detect_races` is off in
            the copy.
        max_steps: maximum number of steps for which the others go on."""
        return try_race(self, race, outcome, max_steps)

    def allocation_site(self, machine: Machine, address: int, process: int = 0) -> Optional[dict]:
        """Returns who made the object at an address, as `last_writer` does."""
        return self._origin(machine, address, process, True)

    def _origin(self, machine: Machine, address: int, process: int, made: bool) -> Optional[dict]:
        found = self._native.origin(machine.number, process, address, made)
        return found and {"thread": found[0], "step": found[1], "shown": found[2]}

    def tag(self, machine: Machine, address: int, name: str, process: int = 0) -> None:
        """Gives the object at an address a name; an empty name removes it."""
        self._native.tag(machine.number, process, address, name)

    def tags(self) -> list[tuple[int, int, int, str]]:
        """Returns the names given with `tag`: machine, process, address, name."""
        return self._native.tags()

    def faults(self) -> list[Fault]:
        """Returns every fault that can be brought about now, ordered by part: network, call, thread, process, machine.
        Each was tried on a copy of the world, so `step(fault.step)` succeeds. Faults that need a place or an amount are
        not listed: `disk-space`, `open-files`, `refuse`, `tear`, `rot`, and the clock's steps."""
        return [Fault(*f) for f in self._native.faults()]

    def each_failed_syscall(self, outcome: Callable[[World], object], error: str = "ENOSPC", *,
                         only: Optional[Callable[[FileSyscall], object]] = None) -> FailedSyscalls:
        """Runs a copy of this world once for each system call with which a program changes a file (`FileSyscall`), and lets that one
        call fail. It lists the runs whose outcome differs, such as a program that says "saved" although a write failed:

            print(world.each_failed_syscall(lambda world: (world.run(), world.machines[0].read_file("/data/state"))[1]))

        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too, so it can
            assert. It must depend only on its world, and is called once without a fault first. Calls count while it runs
            the world with `run`, `run_to`, or `Thread.until`, not in single steps.
        error: the call returns this error and does nothing, and later calls succeed: `ENOSPC`, `EIO`, or another. With
            `"disk_full"`, the disk is full from this call on: a write of several pages writes all but the last on Linux, returns how
            much it wrote, and every later call that needs room fails.
        only: fails only the calls for which this returns true, such as `lambda call: call.path.startswith("/data/")`.

        Calls that commonly do not return the error are not failed."""
        return each_failed_syscall(self, outcome, error, only)

    def each_short_io(self, outcome: Callable[[World], object], count: int = 1, *,
                      only: Optional[Callable[[IoCall], object]] = None) -> ShortTransfers:
        """Runs a copy of this world once for each `read` and `write` system call that transfers more than `count` bytes, and lets that
        one call transfer only `count`. Systems may do so at any time, mostly on sockets and pipes. It lists the runs whose outcome
        differs, such as a program that ignores what `InputStream.read` returns:

            print(world.each_short_io(lambda world: (world.run(), world.machines[0].console)[1]))

        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too, so it can
            assert. It must depend only on its world, and is called once without a short call first. Calls count while it
            runs the world with `run`, `run_to`, or `Thread.until`, not in single steps.
        only: cuts only the calls for which this returns true, such as `lambda call: call.call == "read" and call.path == "/data/log"`.

        Datagrams, and files on Windows, are never short. The JVM's own reads of classes count too; they are few after a program has
        started."""
        return each_short_io(self, outcome, count, only)

    def trace(self, until: object, show: Optional[Callable[[Thread], object]] = None, *, when: Optional[Callable[[Thread], object]] = None,
              most: int = 10_000, **options: Any) -> list[Hit]:
        """Runs a copy of this world as `run` does, and returns each time a thread reached one of the points (`Hit`): its number,
        the thread, the place, the step, and what `show` says of it. This world stays as it is. It makes a list of the
        program's own events, such as each sale a clerk records or each message an actor handles:

            for hit in world.trace("Shop.record", show=lambda thread: thread.evaluate("customer")):
                print(hit)

        show: called with the thread at the point; what it returns is `Hit.shown`. An exception is kept in words, so an
            expression that can't be worked out at some hit doesn't end the trace.
        when: only the times for which this returns true; the others still count in `Hit.number`, as they do for
            `each_delayed_hit`.
        most: the number of hits listed at most. Other options are `run`'s (`hold`, `seconds`, `max_steps`)."""
        return trace(self, until, show, when, most, options)

    def each_delayed_hit(self, point: Union[Point, str], outcome: Callable[[World], object], *,
                         when: Optional[Callable[[Thread], object]] = None, show: Optional[Callable[[Thread], object]] = None,
                         seconds: Optional[float] = None, detach: bool = False, return_value: object = None,
                         shard: tuple[int, int] = (1, 1), on_run: Optional[Callable[[DelayedHit], object]] = None, most: int = 100,
                         max_steps: Optional[int] = 1_000_000_000) -> DelayedHits:
        """Runs a copy of this world once for each time a thread reaches a point, and in that run holds the thread there until
        the others are idle; then it lets go, and `outcome` finishes the run. It lists the runs whose outcome differs. The
        point is the program's own notion of a step that may come late: a write to its journal, the delivery of a message,
        the store of a result:

            print(world.each_delayed_hit("Shop.record", lambda world: (world.run(), world.machines[0].console)[1]))

        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
            called once on a copy without a delay first.
        when: only the times for which this returns true of the thread at the point (see `run`).
        show: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
        seconds: how much time may go by for the others while the thread is held, as `run` takes it. Without it, as much as
            they wait for, so their time-outs fire: give `seconds=0` to see only what the others do at once.
        detach: only the call is late, not the thread that makes it, which goes on as if the call were done (`Thread.detach_call`). The
            point is then a method.
        return_value: with `detach`, what the call returns to that thread. Without it: null, 0 or false.
        shard: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
        on_run: called with each entry as soon as its run has ended, such as `print`.
        most: the number of times tried at most; `DelayedHits.cut` says whether there were more.

        The times are counted in a plain run from here (`trace` lists them with the same numbers), so `outcome` should run the
        world plainly too. This is no search: as many runs as times at the point, each with one thread held once."""
        return each_delayed_hit(self, Sweep(as_point(point), when, show, shard, on_run, most, max_steps), outcome, seconds, detach, return_value)

    def each_altered_hit(self, point: Union[Point, str], change: Callable[[Thread], object], outcome: Callable[[World], object], *,
                         when: Optional[Callable[[Thread], object]] = None, show: Optional[Callable[[Thread], object]] = None,
                         shard: tuple[int, int] = (1, 1), on_run: Optional[Callable[[AlteredHit], object]] = None,
                         most: int = 100, max_steps: Optional[int] = 1_000_000_000) -> AlteredHits:
        """Runs a copy of this world once for each time a thread reaches a point. In that run, `change` does something to the thread there;
        then `outcome` finishes the run. It lists the runs whose outcome differs. `each_skipped_call`, `each_repeated_call`,
        `each_thrown_exception` and `each_clock_shift` are such sweeps for one change each; this one takes any other:

            def negative(thread):
                thread.calls[0].change("amount", -1)
            print(world.each_altered_hit("Till.pay", negative, lambda world: (world.run(), world.machines[0].console)[1]))

        change: called with the thread at the point, in the copy. What it returns does not matter; an exception ends the sweep.
        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
            called once on a copy without a change first.
        when: only the times for which this returns true of the thread at the point (see `run`).
        show: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
        shard: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
        on_run: called with each entry as soon as its run has ended, such as `print`.
        most: the number of times tried at most; `AlteredHits.cut` says whether there were more."""
        return each_altered_hit(self, Sweep(as_point(point), when, show, shard, on_run, most, max_steps), outcome, "hit altered", change)

    def each_skipped_call(self, method: Union[Point, str], outcome: Callable[[World], object], *, return_value: object = None,
                          when: Optional[Callable[[Thread], object]] = None, show: Optional[Callable[[Thread], object]] = None,
                          shard: tuple[int, int] = (1, 1), on_run: Optional[Callable[[AlteredHit], object]] = None,
                          most: int = 100, max_steps: Optional[int] = 1_000_000_000) -> AlteredHits:
        """Runs a copy of this world once for each call of a method, and in that run the call does nothing and returns at once; then
        `outcome` finishes the run. It lists the runs whose outcome differs: what does the program do if one message is lost, or if
        one store, notification or cleanup is left out?

            print(world.each_skipped_call("Mailbox.offer", lambda world: (world.run(), world.machines[0].console)[1], return_value=True))

        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
            called once on a copy without a change first.
        return_value: what the skipped call returns, as `Thread.force_return` takes it. Without it: null, 0 or false.
        when: only the times for which this returns true of the thread at the point (see `run`).
        show: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
        shard: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
        on_run: called with each entry as soon as its run has ended, such as `print`.
        most: the number of times tried at most; `AlteredHits.cut` says whether there were more."""
        return each_altered_hit(self, Sweep(as_point(method), when, show, shard, on_run, most, max_steps), outcome, "call skipped",
                                 lambda thread: thread.force_return(return_value))

    def each_repeated_call(self, method: Union[Point, str], outcome: Callable[[World], object], *,
                          when: Optional[Callable[[Thread], object]] = None, show: Optional[Callable[[Thread], object]] = None,
                          shard: tuple[int, int] = (1, 1), on_run: Optional[Callable[[AlteredHit], object]] = None,
                          most: int = 100, max_steps: Optional[int] = 1_000_000_000) -> AlteredHits:
        """Runs a copy of this world once for each call of a method, and in that run the call is made twice, one after the other, with
        the same arguments; then `outcome` finishes the run. It lists the runs whose outcome differs: is a message that arrives
        twice handled once?

            print(world.each_repeated_call("Orders.receive", lambda world: (world.run(), world.machines[0].console)[1]))

        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
            called once on a copy without a change first.
        when: only the times for which this returns true of the thread at the point (see `run`).
        show: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
        shard: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
        on_run: called with each entry as soon as its run has ended, such as `print`.
        most: the number of times tried at most; `AlteredHits.cut` says whether there were more."""
        return each_altered_hit(self, Sweep(as_point(method), when, show, shard, on_run, most, max_steps), outcome, "call repeated",
                                 lambda thread: thread.repeat_call())

    def each_thrown_exception(self, point: Union[Point, str], outcome: Callable[[World], object], exception: str, message: Optional[str] = None, *,
                              when: Optional[Callable[[Thread], object]] = None, show: Optional[Callable[[Thread], object]] = None,
                              shard: tuple[int, int] = (1, 1), on_run: Optional[Callable[[ThrownException], object]] = None,
                              most: int = 100, max_steps: Optional[int] = 1_000_000_000) -> ThrownExceptions:
        """Runs a copy of this world once for each time a thread reaches a point, and in that run the thread throws an exception there;
        then `outcome` finishes the run. It lists the runs whose outcome differs. With a method as the point, one call of it
        fails per run: a pool that refuses one task, a listener that throws for one message, a connection that breaks once:

            print(world.each_thrown_exception("Kitchen.cook", lambda world: (world.run(), world.machines[0].console)[1],
                                        "java.util.concurrent.RejectedExecutionException"))

        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
            called once on a copy without a failure first.
        exception, message: what is thrown, as `Thread.throw_exception` takes it.
        when: only the times for which this returns true of the thread at the point (see `run`).
        show: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
        shard: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
        on_run: called with each entry as soon as its run has ended, such as `print`.
        most: the number of times tried at most; `ThrownExceptions.cut` says whether there were more.

        The times are counted as in `trace` and `each_delayed_hit`."""
        return each_thrown_exception(self, Sweep(as_point(point), when, show, shard, on_run, most, max_steps), outcome, exception, message)

    def each_clock_shift(self, seconds: float, outcome: Callable[[World], object], *, package: Optional[str] = None,
                         when: Optional[Callable[[Thread], object]] = None, show: Optional[Callable[[Thread], object]] = None,
                         shard: tuple[int, int] = (1, 1), on_run: Optional[Callable[[ClockShift], object]] = None,
                         most: int = 100, max_steps: Optional[int] = 1_000_000_000) -> ClockShifts:
        """Runs a copy of this world once for each time the program reads the wall clock, and in that run somebody sets the clock
        forward or back just before; then `outcome` finishes the run. It lists the runs whose outcome differs. A lease, a token's
        end, a cache's entry or an id made of the time must bear that:

            print(world.each_clock_shift(-3600, lambda world: (world.run(), world.machines[0].console)[1]))

        The clock keeps the change, as after a correction by hand or by NTP. `System.nanoTime`, timeouts and `Thread.sleep` don't
        go by this clock. Reads by the JDK or the JVM for itself are left out.

        seconds: more than 0 sets the clock forward, less sets it back.
        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
            called once on a copy without a change first. Leave out what shows the time.
        package: only reads whose innermost method that is not the JDK's is in this package or class.
        when: only the reads for which this returns true of the thread there (see `run`).
        show: called with the thread there; what it returns is the entry's `shown`, as for `trace`.
        shard, on_run: as for `each_delayed_hit`.
        most: the number of reads tried at most; `ClockShifts.cut` says whether there were more."""
        return each_clock_shift(self, Sweep(READS, when, show, shard, on_run, most, max_steps), seconds, outcome, package)

    def each_spurious_wakeup(self, outcome: Callable[[World], object], *, package: Optional[str] = None,
                             when: Optional[Callable[[Thread], object]] = None, show: Optional[Callable[[Thread], object]] = None,
                             shard: tuple[int, int] = (1, 1), on_run: Optional[Callable[[AlteredHit], object]] = None,
                             most: int = 100, max_steps: Optional[int] = 1_000_000_000) -> AlteredHits:
        """Runs a copy of this world once for each time a thread waits in `Object.wait` or `LockSupport.park`, and in that run the
        wait ends at once for no reason; then `outcome` finishes the run. It lists the runs whose outcome differs. Java allows such
        a wake-up at any time, and a permit left over from an earlier `unpark` has the same effect, so every wait belongs in a loop
        that checks its condition and the time that is left:

            print(world.each_spurious_wakeup(lambda world: (world.run(), world.machines[0].console)[1]))

        Waits inside the JDK count too when the program called it: for a lock, a condition, a queue, a future. `Thread.sleep` and
        entering a `synchronized` block do not end early and are left out.

        outcome: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
            called once on a copy without a wake-up first.
        package: only waits whose innermost method that is not the JDK's is in this package or class.
        when: only the waits for which this returns true of the thread there (see `run`).
        show: called with the thread there; what it returns is the entry's `shown`, as for `trace`.
        shard, on_run: as for `each_delayed_hit`.
        most: the number of waits tried at most; `AlteredHits.cut` says whether there were more."""
        return each_spurious_wakeup(self, Sweep(blocks(), when, show, shard, on_run, most, max_steps), outcome, package)

    def partition(self, *groups: Iterable[Machine]) -> None:
        """Cuts every link between machines of different groups, in both directions. A machine in no group is alone."""
        for step in self._native.partition([[m.number for m in group] for group in groups]):
            self._native.step(step)

    def heal(self) -> None:
        """Mends every link that is cut."""
        for step in self._native.heal():
            self._native.step(step)

    def state_equals(self, other: World) -> bool:
        """Whether two worlds have identical state."""
        return self._native == other._native

    def save(self, path: str) -> None:
        """Saves the world to a file for `World.load` to read back, requiring the same version of determino and the same JDK.
        With `world.history`, everything available to rewind is saved too, so whoever loads it can go forward or backward from
        the same place. `determino.cached` manages saving and rebuilding automatically."""
        self._native.save(path)

    @staticmethod
    def load(path: str) -> World:
        _cached.note_input(path)
        world = World()
        world._native = _NativeWorld.load(path)
        return world
