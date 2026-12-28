"""The library's exceptions."""


class DeterminoError(Exception):
    """Base class of `NotReached` and `NotModelled`. Wrong arguments raise ValueError."""


class NotReached(DeterminoError):
    """A run ended before reaching the requested place."""


class NotModelled(DeterminoError, RuntimeError):
    """The program wants something that isn't emulated; the message names it. The native module raises it."""
