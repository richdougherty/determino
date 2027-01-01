"""Places where a run can stop, and the words that name them."""

from __future__ import annotations

from typing import TYPE_CHECKING, Any, Optional, Union

from ._determino import point_text, point_words

if TYPE_CHECKING:
    from ._values import Call


class Point:
    """A place where a thread stops before doing what is there."""

    def __init__(self, *words: object):
        self.words = [str(w) for w in words]

    def __repr__(self) -> str:
        return f"{self.words[0]}({', '.join(map(repr, self.words[1:]))})"

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Point) and self.words == other.words

    def __hash__(self) -> int:
        return hash(tuple(self.words))


def method(name: str, called_from: str = "") -> Point:
    """The first instruction of `Class.method`, or `Class.method(I)V` with a descriptor when there are overloads. If it has no
    code, as in an interface, the first instruction of whatever implements it: `method("java.sql.Connection.commit")` is the
    `commit` of every driver and of every proxy.

    called_from: only when the method that called it is this one, as in `method("Connection.commit", called_from="Pool.close")`.

    Classes can be named with or without their package."""
    return Point("method", name, "from", called_from) if called_from else Point("method", name)


def returns(name: str) -> Point:
    """A return from `Class.method`, before the method's call ends. The value that it returns is the last of
    `thread.calls[0].operands`. A call that ends with an exception does not return."""
    return Point("returns", name)


def reads_socket(port: Optional[int] = None) -> Point:
    """A read from a TCP connection, before the thread reads; with a port, only from a connection that has this port at
    either end."""
    return Point("socket", "read", "" if port is None else port)


def writes_socket(port: Optional[int] = None) -> Point:
    """A write to a TCP connection, before the thread writes; with a port, only to a connection that has this port at
    either end."""
    return Point("socket", "write", "" if port is None else port)


def changes_file(path: str = "") -> Point:
    """A system call of a program that changes a file, before it is made: it writes, resizes, syncs, creates, empties, renames,
    links or removes a file, or makes a directory. With a path, only files whose path begins with it: `changes_file("/data/")`.
    `Thread.file_syscall` says what the call does. Stores to a mapped file are not system calls, but `force` is."""
    return Point("file", path)


def dead_local(class_name: str = "") -> Point:
    """A step at which a real JVM could collect garbage while the thread has an object of this class, or of a subclass, in a
    local variable that nothing reads again. `Thread.dead_locals` lists these variables, and `Thread.clear_local` releases one."""
    return Point("dead", "local", class_name)


def stack_depth(calls: int) -> Point:
    """The first instruction of a method when the thread has at least this many calls on its stack: to stop in a recursion
    before it overflows the stack."""
    return Point("stack", "depth", calls)


def allocates_memory(size: Optional[int] = None) -> Point:
    """An allocation outside the heap, before it is made: by `Unsafe.allocateMemory`, as for a direct buffer or an arena, or a
    mapping of a file. With a size in bytes, only one of that size."""
    return Point("allocates", "memory", "" if size is None else size)


def frees_memory(address: Optional[int] = None) -> Point:
    """A free of native memory, or an unmapping, before it is done. With an address, only of that block:
    `frees_memory(block.address)`, where `block` is one of `Process.native_blocks`."""
    return Point("frees", "memory", "" if address is None else address)


def uses_memory(address: Optional[int] = None) -> Point:
    """A load, store, swap, free, or write by a system call that uses native memory, before it is done. With the address of a
    block, only one that touches this block."""
    return Point("uses", "memory", "" if address is None else address)


def blocks(name: str = "") -> Point:
    """The thread cannot continue on its own: it waits for a lock, a notification, another thread, a system call, or a time.
    With a name, only for a monitor or a lock of this class: `blocks("Till")`, `blocks("ReentrantLock")`. `World.thread_states` says
    who has the lock."""
    return Point("blocks", name) if name else Point("blocks")


def throws(name: str = "") -> Point:
    """A `throw` of an exception of this class or of a subclass, before it is thrown; without a name, of any exception.
    The exception is the last of `thread.calls[0].operands`."""
    return Point("throws", name) if name else Point("throws")


def line(where: str, number: int) -> Point:
    """The first instruction of a source line, in `Class` or `Class.method`."""
    return Point("line", where, number)


def instruction(where: str, at: int) -> Point:
    """The instruction of `Class.method` at byte offset `at`, as numbered by `javap -c` and `Call.bytecode`."""
    return Point("instruction", where, at)


def place(name: str, kind: str = "") -> Point:
    """A step on `Class.field` of any object, on an array element such as `int[]`, or on `Class` itself as a lock. The kind:
    load, store, swap, lock, try lock, unlock, wait, notify, or any other kind shown by `Thread.next_step`; or `changes`, a
    store or swap whose value differs from the present one. Without a kind: any."""
    return Point("place", name, kind)


def text(words: str) -> Point:
    """A step whose description, as returned by `Thread.next_step`, contains these words."""
    return Point("text", words)


def creates(name: str) -> Point:
    """The allocation of an object of this class, or of an array such as `creates("Node[]")`. `Thread.fail` can make it fail."""
    return Point("new", name)


def begins(name: str = "") -> Point:
    """The very beginning of a thread with this name, or of any thread."""
    return Point("begins", name)


def parks(name: str = "") -> Point:
    """Before `LockSupport.park` of the thread with this name, or of any thread. Includes those of `java.util.concurrent`."""
    return Point("parks", name)


def unparks(name: str = "") -> Point:
    """Before `LockSupport.unpark` of the thread with this name, or of any thread. Includes those of `java.util.concurrent`."""
    return Point("unparks", name)


def interrupts(name: str = "") -> Point:
    """Before `Thread.interrupt` of the thread with this name, or of any thread."""
    return Point("interrupts", name)


def starts(name: str = "") -> Point:
    """Before `Thread.start` of the thread with this name, or of any thread."""
    return Point("starts", name)


def outputs(words: str) -> Point:
    """A machine has just written these words to its console during this run. For one machine, use `machine.outputs(words)`."""
    return Point("says", "", words)


#: A thread is gone: `world.run(until={thread: ENDS}, hold=...)`; of any thread, one that ends on this run.
ENDS = Point("ends")


def next_line_point(calls: list[Call], into: bool) -> Point:
    """The next source line of the innermost call, or of a call that it makes."""
    return Point("into" if into else "next", len(calls), calls[0].line or 0)


def as_point(p: Union[Point, str]) -> Point:
    """`Class.method`, `Class.method:12`, `Class:12`, `Class.method@16`, a step: `store Class.field`, `new Class`,
    `begins NAME`, `ends` or `outputs WORDS`; `returns Class.method`, `throws` or `throws Class`, `Class.method from
    Class.caller`; `reads socket` or `writes socket`, and a port after it for the connections of that port; `changes file`,
    and the beginning of a path after it; `allocates memory`, `frees memory` or `uses memory`, and a number after it; `dead local`,
    and a class after it; `stack depth`, and a number of calls after it; `blocked`, or `blocked on` and the class of a lock;
    `place Class.field`, any step there; `text WORDS`, a step whose description has these words; `machine 1 outputs WORDS`."""
    if isinstance(p, Point):
        return p
    return Point(*point_words(p))


def as_place(p: Union[Point, str]) -> Point:
    """`Till.balance`, with or without a kind before it: `store Till.balance`."""
    if isinstance(p, Point):
        return p
    kind, _, name = p.strip().rpartition(" ")
    return place(name, kind.strip())


def typed(p: Point) -> str:
    """A point as `as_point` reads it: `store Till.balance`, `Till.pay:6`, `new Node`."""
    return point_text(p.words)


def as_points(until: Any) -> list[Point]:
    """None, a point, or several."""
    if until is None:
        return []
    if isinstance(until, (Point, str)):
        return [as_point(until)]
    return [as_point(p) for p in until]


def points_by_thread(until: Any) -> list[tuple[Any, Point]]:
    """Each point after the threads that it is for, or after their name if a script gives one. An empty list of threads means all of them."""
    if isinstance(until, dict):
        return [(t if isinstance(t, str) else [t.who], p) for t, points in until.items() for p in as_points(points)]
    return [([], p) for p in as_points(until)]


def is_class(name: str, wanted: str) -> bool:
    """`java.util.Map$Entry` is `java.util.Map$Entry`, `Map$Entry` and `Entry`, and `Map.Entry` as Java's code has it."""
    ends = ("." + wanted, "$" + wanted)
    return any(n == wanted or n.endswith(ends) for n in (name, name.replace("$", ".")))
