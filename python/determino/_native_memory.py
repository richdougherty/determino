"""Memory outside a JVM's heap: its blocks, and what the program did wrong with them."""

from __future__ import annotations

from typing import NamedTuple, Optional


class NativeSite(NamedTuple):
    """Where a thread used native memory."""

    #: The thread's name.
    thread: str
    #: Its active calls then, innermost first and at most 16, as a stack trace has them: `Main.run(Main.java:12)`.
    #: The calls of `Unsafe` itself are left out.
    calls: list[str]


class NativeBlock(NamedTuple):
    """A block of memory outside the heap, or a mapping of a file."""

    #: The address of its first byte.
    address: int
    #: Its size in bytes.
    size: int
    #: Whether it is a mapping of a file. Otherwise it comes from `Unsafe.allocateMemory`, as do direct buffers and arenas.
    mapped: bool
    #: Where it was allocated or mapped.
    allocated: NativeSite
    #: Where it was freed or unmapped, or None.
    freed: Optional[NativeSite]


class NativeAccessError(NamedTuple):
    """An access to native memory, or a free, that is wrong. `str` of it is the message that `NativeMemoryError` has."""

    #: `use after free`, `out of bounds`, `double free`, `invalid free`, `use after unmap`, or `uninitialized read`.
    error: str
    #: What the thread was about to do: `load`, `store`, `swap`, `free`, or `system call`.
    access: str
    #: The address, and how many bytes from there; 0 bytes for a free. Of several (`occurrences`) it is the first one's.
    address: int
    size: int
    #: The thread that did it, and its calls.
    site: NativeSite
    #: The block that the address is in, or the nearest one if it is close. None if there is none.
    block: Optional[NativeBlock]
    #: How many times the thread did the same in the same calls to the same block, for example in a loop.
    occurrences: int
    #: The message.
    text: str

    def __str__(self) -> str:
        return self.text


def _site(found: tuple[str, list[str]]) -> NativeSite:
    return NativeSite(*found)


def as_block(found: tuple) -> NativeBlock:
    address, size, mapped, allocated, freed = found
    return NativeBlock(address, size, mapped, _site(allocated), _site(freed) if freed else None)


def as_error(found: tuple) -> NativeAccessError:
    error, access, address, size, by, block, occurrences, text = found
    return NativeAccessError(error, access, address, size, _site(by), as_block(block) if block else None, occurrences, text)
