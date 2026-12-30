"""What the compiler made of a method."""

from __future__ import annotations

from typing import Callable, Union

#: Which way, counted from 0; or a function that says so of the text of what a choice is about; or a class, for `receiver`.
Way = Union[int, str, Callable[[str], int]]


def way_for_class(name: str, what: str) -> int:
    """The way in which the method of this class is inlined; 0, which leaves the call a call, if there is none."""
    ways = [way.partition(" ") for way in what[what.rfind(": 1 ") + 2 :].split(", ")]
    # OpenJ9 always has a call for objects of other classes.
    for wanted in (name, f"{name} or a call"):
        for number, _, of in ways:
            if of == wanted or of.endswith("." + wanted):
                return int(number)
    return 0


class Compiled:
    """Details of a compiled method: its compilation number and the choices made (what each choice was about, which way was
    taken out of how many, and where)."""

    def __init__(self, entry: int, number: int, is_discarded: bool, choices: list[tuple[str, int, int, str]]):
        self.number, self.choices = number, choices

    def __repr__(self) -> str:
        taken = "".join(f"\n  {about} {taken} of {of}: {what}" for about, taken, of, what in self.choices)
        return f"<compiled with {self.number}>{taken}"
