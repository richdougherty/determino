"""What goes with a breakpoint: a condition, and a message that is printed instead of a stop."""
from __future__ import annotations

import json
import re
from typing import Callable

from . import Array, NotModelled, Object, Thread, address, class_name
from ._expressions import LITERAL, PLACE, Refused, Scope, follow

#: What reading an expression raises if it has no value here.
NO_VALUE = (NotModelled, Refused, ValueError, KeyError, IndexError, AttributeError, TypeError, OverflowError)


def value(words: str, t: Thread, call: int, is_kept: bool = False) -> object:
    """Of a Java expression in this call of the thread."""
    words = words.strip()
    first = re.match(r"\w+", words)
    calls = t.calls
    if first and calls and re.fullmatch(PLACE, words) and first[0] in calls[call].values:
        found = calls[call].values[first[0]]
        return follow(found, words[len(first[0]):])
    scope = Scope(t, call)
    return scope.evaluate_to_keep(words) if is_kept else scope.evaluate(words)


def text(v: object) -> str:
    if isinstance(v, bool) or v is None:
        return {True: "true", False: "false", None: "null"}[v]
    if isinstance(v, str):
        return json.dumps(v, ensure_ascii=False)
    if isinstance(v, Array):
        return f"{class_name(v).removesuffix('[]')}[{len(v)}]"
    return f"{class_name(v)}@{address(v)}" if isinstance(v, Object) else str(v)


def holds(condition: str, t: Thread, says: Callable[[str], None]) -> bool:
    """Whether the condition is true where the thread stands. One without a value holds, and `says` gets the reason."""
    m = re.fullmatch(r"(.+?)\s*(==|!=|<=|>=|<|>)\s*(.+)", condition)
    try:
        if not m or not all(re.fullmatch(f"{PLACE}|{LITERAL}", side) for side in (m[1], m[3])):
            return value(condition, t, 0) is True
        a, b = value(m[1], t, 0), value(m[3], t, 0)
        return {"==": lambda: a == b, "!=": lambda: a != b, "<=": lambda: a <= b, ">=": lambda: a >= b,
                "<": lambda: a < b, ">": lambda: a > b}[m[2]]()
    except NO_VALUE as e:
        says(f"the condition {condition}: {e}")
        return True


def message(log: str, t: Thread) -> str:
    """The message with the value of each `{expression}`."""
    def one(m: re.Match) -> str:
        try:
            return text(value(m[1], t, 0))
        except NO_VALUE as e:
            return f"<{e}>"
    return re.sub(r"\{([^}]*)\}", one, log)
