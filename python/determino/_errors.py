"""The library's exceptions."""


class DeterminoError(Exception):
    """Base class of `NotReached`, `NotModelled`, and `NativeMemoryError`. Wrong arguments raise ValueError."""


class NotReached(DeterminoError):
    """A run ended before reaching the requested place."""


class NotModelled(DeterminoError, RuntimeError):
    """The program wants something that isn't emulated; the message names it. The native module raises it."""


class NativeMemoryError(DeterminoError):
    """The program used memory outside the heap wrongly: after it was freed or unmapped, beside a block, or, where a script
    asks for it, before anything was written there; or it freed what is no block. The message says which thread did it and
    where, and where the block was allocated and freed. `Process.native_memory_errors` has the same as data."""
