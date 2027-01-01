"""What the compiler made of a method."""

from __future__ import annotations

from typing import Callable, NamedTuple, Union

from ._usage import Instruction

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


class UncompiledPlace(NamedTuple):
    """An instruction the compiler generated no code for: `Compiled.uncompiled`.

    method: the method it belongs to, such as `shop.Till.pay`: the compiled method or one inlined into it.
    instruction: the instruction.
    reason: `unresolved` if the compiler does not know the class, field, or method it names: C2 if the instruction has not run yet,
        C1 if the class is not loaded. `branch never taken` if a `branch` choice said so."""

    method: str
    instruction: Instruction
    reason: str


class Compiled:
    """Details of a compiled method: its compilation number and the choices made (what each choice was about, which way was
    taken out of how many, and where).

    uncompiled: the instructions left without code. A thread that reaches one continues in the interpreter; C1's code first
        resolves what it names. Empty if the whole method is compiled. Instructions that throw an exception and checks that can
        fail are not listed."""

    def __init__(
        self,
        entry: int,
        number: int,
        is_discarded: bool,
        choices: list[tuple[str, int, int, str]],
        uncompiled: list[UncompiledPlace],
    ):
        self.number, self.choices, self.uncompiled = number, choices, uncompiled

    def __repr__(self) -> str:
        taken = "".join(f"\n  {about} {taken} of {of}: {what}" for about, taken, of, what in self.choices)
        left = "".join(
            f"\n  not compiled, {reason}: {method}:{i.bytecode_index if i.line is None else i.line} {i.text}" for method, i, reason in self.uncompiled
        )
        return f"<compiled with {self.number}>{taken}{left}"
