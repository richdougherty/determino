"""What the compiler made of a method."""

from __future__ import annotations

from typing import Callable, Union

#: Which way, counted from 0; or a function that says so of the text of what a choice is about.
Way = Union[int, Callable[[str], int]]


class Compiled:
    """Details of a compiled method: its compilation number and the choices made (what each choice was about, which way was
    taken out of how many, and where)."""

    def __init__(self, entry: int, number: int, is_discarded: bool, choices: list[tuple[str, int, int, str]]):
        self.number, self.choices = number, choices

    def __repr__(self) -> str:
        taken = "".join(f"\n  {about} {taken} of {of}: {what}" for about, taken, of, what in self.choices)
        return f"<compiled with {self.number}>{taken}"
