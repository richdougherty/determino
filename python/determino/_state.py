"""A world's own state (`World.state`) as lines of text, for the debugger and the screen."""
from __future__ import annotations

import json
from typing import Iterator, Optional

#: The key of what stands for something that isn't given whole, and of its first elements.
MORE, FIRST = "...", "first"


def is_cut(value: object) -> bool:
    """Whether this stands for something that isn't given whole."""
    return isinstance(value, dict) and MORE in value and set(value) <= {MORE, FIRST}


def count(value: object) -> Optional[int]:
    """How many elements there are of something that isn't given whole."""
    words = str(value[MORE]).split() if is_cut(value) else []
    return int(words[0]) if words and words[0].isdigit() else None


def is_plain(value: object) -> bool:
    """Whether it fits in a line: a number, a text, or a short list of those."""
    if isinstance(value, list):
        return len(value) <= 16 and not any(isinstance(v, (dict, list)) for v in value)
    return not isinstance(value, dict) or not value


def brief(value: object) -> str:
    """What a line says of a value: itself if it is plain, and else how much there is."""
    if is_cut(value):
        return str(value[MORE])
    if is_plain(value):
        return json.dumps(value, ensure_ascii=False)
    return ""


def parts(value: object) -> list[tuple[str, object]]:
    """What is in a value, each with its key or index."""
    if is_cut(value):
        value = value.get(FIRST, [])
    if isinstance(value, str):
        return [("", value)]
    return list(value.items()) if isinstance(value, dict) else [(str(i), v) for i, v in enumerate(value)]


def lines(value: object, indent: int = 0) -> Iterator[str]:
    """All of a value, a key in a line, what is in it indented below."""
    if is_plain(value) and not is_cut(value) or is_cut(value) and FIRST not in value:
        yield f"{'  ' * indent}{brief(value)}"
        return
    if is_cut(value):
        yield f"{'  ' * indent}{brief(value)}, of which the first:"
        indent += 1
    for key, v in parts(value):
        said, first = brief(v), v.get(FIRST) if is_cut(v) else None
        is_short = first is not None and (isinstance(first, str) or not any(isinstance(x, (dict, list)) for x in first))
        if first is not None:
            said += f", of which the first: {json.dumps(first, ensure_ascii=False) if is_short else ''}"
        yield f"{'  ' * indent}{key}: {said}".rstrip()
        if not is_plain(v) and not is_short and (first is not None or not is_cut(v)):
            yield from lines(v if first is None else first, indent + 1)
