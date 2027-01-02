"""Python interface to determino's emulated world.

    import determino

    world = determino.World()
    jvm = world.java("classes", "Main")          # a machine; its JVM has started, and stands before the class Main
    a = jvm.begin("a")                           # goes on until a thread of that name begins
    a.until("Cache.put:42")                      # alone until it is about to do the first instruction of that line
    world.run(hold=[a])                          # all others go on until nothing can happen
    print(a.calls[0], jvm.static_field("Main.cache").size)
    world.run()                                  # and a goes on too, to the end
    print(jvm.console)

Nothing happens by itself. A world is plain data: `world.copy()` creates an independent copy, and `world.step(...)` runs
any single step named by `world.possible_steps()`. Identical calls give the same run each time."""

from os import PathLike
from pathlib import Path
from types import FunctionType

from typing import Optional, Union

from ._compiled import Compiled, UncompiledPlace, Way
from ._determino import COMPILE_CHOICES, COMPONENTS
from ._determino import use_expression_compiler as _use_expression_compiler
from ._errors import DeterminoError, NativeMemoryError, NotModelled, NotReached
from ._files import FileState
from ._cached import cached
from ._machine import Machine
from ._native_library import JavaException, NativeCall, NativeLibrary
from ._native_memory import NativeAccessError, NativeBlock, NativeSite
from ._network import Datagram, Flow, InFlight, NetworkSummary, Sockets, SocketState
from ._points import (ENDS, Point, allocates_memory, begins, blocks, changes_file, creates, dead_local, frees_memory, instruction, interrupts, line, method, parks, place, reads_socket, returns, stack_depth, starts, outputs, text,
                      throws, unparks, uses_memory, writes_socket)
from ._process import Clearable, Process
from ._profile import Profile, Steps
from ._dropped import DroppedReplies, DroppedReply, Reply
from ._split import Split, Splits
from ._failed import (FailedSyscall, FailedSyscalls, FileSyscall, IoCall, PowerCut, PowerCuts, ShortTransfer,
                      ShortTransfers)
from ._served import Connection, DatagramPeer, Server
from ._replayed import Replayed, lines, mysql_packets
from ._client import Client
from ._exchanges import Exchange, Exchanges
from ._policy import Policy
from ._schedule import NotExportable, Schedule
from ._scripted import File, ScriptedProcess
from ._thread import Hold, DeadLocal, Conflict, Thread, AccessSummary, Accesses
from ._happens_before import HappensBeforeChain, HappensBeforeStep
from ._timeline import StateSpan, ThreadTimeline, Timeline
from ._tried import TriedOrder, TriedRace
from ._times import PendingEvent
from ._usage import ClockState, HeapUsage, Instruction, MonitorState
from ._values import Array, Call, Object, Slot, address, class_name, fields
from ._views import View, Views
from ._clock_shifted import ClockShift, ClockShifts
from ._altered import AlteredHit, AlteredHits
from ._traced import DelayedHit, DelayedHits, ThrownException, ThrownExceptions, Hit
from ._virtual_thread import VirtualThread
from ._analysis import Analysis
from ._world import Access, Bookmark, Ended, Fault, LeakedFile, LockAcquisition, LockOrderInversion, LoggedAccess, LostUpdate, MissedNotification, NestedAcquisition, Race, Rest, StaleLoad, Traffic, UnpairedCall, UnsyncedOutput, Waits, World



def use_expression_compiler(jar: Union[str, PathLike[str]]) -> None:
    """Compiles Java expressions (`Thread.evaluate`, watches, conditions of breakpoints) with this copy of the Eclipse compiler for
    Java: the jar `org.eclipse.jdt:ecj`, version 3.47.0. It runs in an emulated machine of its own, on the JDK of the program.

    Without this call, the jar is taken from where the environment variable `DETERMINO_ECJ` points, or from Maven's local repository."""
    _use_expression_compiler(Path(jar).read_bytes())


def debug(world: World, source: Optional[str] = None) -> None:
    """Opens the debugger on a world that a script has built, at the moment where the script stands: with its machines,
    held threads, faults, and the servers that the script plays (`Server`). Returns when the session ends.

    source: the directory of the program's source files, to show lines."""
    from .debugger import Debugger, interact
    interact(Debugger(world, source))


__all__ = [
    "Access",
    "AccessSummary",
    "Accesses",
    "Analysis",
    "Array",
    "COMPILE_CHOICES",
    "COMPONENTS",
    "Call",
    "ClockShift",
    "ClockShifts",
    "Client",
    "Exchange",
    "Exchanges",
    "Clearable",
    "ClockState",
    "Compiled",
    "Conflict",
    "Connection",
    "Datagram",
    "DatagramPeer",
    "DeadLocal",
    "DeterminoError",
    "HappensBeforeChain",
    "HappensBeforeStep",
    "Split",
    "Splits",
    "DroppedReplies",
    "DroppedReply",
    "ENDS",
    "Ended",
    "FailedSyscall",
    "FailedSyscalls",
    "IoCall",
    "ShortTransfer",
    "ShortTransfers",
    "Fault",
    "File",
    "FileState",
    "FileSyscall",
    "Flow",
    "HeapUsage",
    "Hold",
    "InFlight",
    "PendingEvent",
    "JavaException",
    "Instruction",
    "LostUpdate",
    "DelayedHit",
    "DelayedHits",
    "AlteredHit",
    "AlteredHits",
    "ThrownException",
    "ThrownExceptions",
    "Hit",
    "Machine",
    "MonitorState",
    "NativeAccessError",
    "NativeBlock",
    "NativeCall",
    "NativeLibrary",
    "NativeMemoryError",
    "NativeSite",
    "NetworkSummary",
    "NotModelled",
    "NotReached",
    "Object",
    "Point",
    "Policy",
    "PowerCut",
    "PowerCuts",
    "Process",
    "Profile",
    "Race",
    "TriedRace",
    "TriedOrder",
    "Replayed",
    "Reply",
    "Rest",
    "NotExportable",
    "Schedule",
    "ScriptedProcess",
    "Server",
    "Slot",
    "SocketState",
    "StateSpan",
    "Sockets",
    "Steps",
    "Thread",
    "ThreadTimeline",
    "Timeline",
    "Traffic",
    "LeakedFile",
    "LockAcquisition",
    "LockOrderInversion",
    "MissedNotification",
    "UncompiledPlace",
    "UnpairedCall",
    "UnsyncedOutput",
    "NestedAcquisition",
    "LoggedAccess",
    "Bookmark",
    "StaleLoad",
    "View",
    "Views",
    "VirtualThread",
    "Waits",
    "Way",
    "World",
    "address",
    "allocates_memory",
    "begins",
    "parks",
    "unparks",
    "interrupts",
    "starts",
    "blocks",
    "changes_file",
    "class_name",
    "creates",
    "dead_local",
    "stack_depth",
    "debug",
    "fields",
    "frees_memory",
    "instruction",
    "line",
    "lines",
    "method",
    "mysql_packets",
    "place",
    "reads_socket",
    "returns",
    "outputs",
    "text",
    "throws",
    "use_expression_compiler",
    "uses_memory",
    "writes_socket",
]

# The private modules only divide the source: users see one module.
for _name in __all__:
    _public = globals()[_name]
    if isinstance(_public, (type, FunctionType)):
        _public.__module__ = __name__
del _name, _public
