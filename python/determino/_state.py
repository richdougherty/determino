"""A world's own state (`World.state`) as lines of text, for the debugger and the screen."""
from __future__ import annotations

import functools
import json
import pathlib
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
    if isinstance(value, dict):
        # By their numbers, if that is what the keys are.
        return sorted(value.items(), key=lambda kv: int(kv[0])) if all(map(str.isdigit, value)) else list(value.items())
    return [(str(i), v) for i, v in enumerate(value)]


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


#: The usual name of what a field of the world's state holds, where the state's own name is another: by the last parts
#: of the field's path, where `*` is any key or index. Only names whose meaning is certain are here.
USUAL = {
    ("processes", "*", "numbers"): "fd_table",
    ("processes", "*", "directory"): "cwd",
    ("processes", "*", "ended"): "exit_status",
    ("processes", "*", "heeds"): "signal_actions",
    ("processes", "*", "since"): "start_time",
    ("processes", "*", "threads", "*", "gone"): "terminated",
    ("machines", "*", "open"): "open_files",
    ("open", "*", "at"): "offset",
    ("open", "*", "users"): "ref_count",
    ("machines", "*", "typed"): "stdin",
    ("disk", "nodes"): "inodes",
    ("nodes", "*", "names"): "link_count",
    ("nodes", "*", "changed"): "mtime",
    ("kept", "*", "pages"): "dirty_pages",
    ("network", "travelling"): "in_flight",
    ("network", "names"): "dns",
    ("sockets", "resting"): "time_wait",
    ("monitors", "waiting"): "wait_set",
    ("monitors", "queues"): "entry_queue",
    ("monitors", "permits"): "park_permits",
    ("Jvm", "interned"): "string_table",
    ("Jvm", "used"): "heap_used",
    ("Jvm", "most_used"): "heap_peak",
    ("Jvm", "heap"): "heap_limit",
    ("classes", "*", "above"): "superclass",
    ("classes", "*", "virtuals"): "vtable",
}


def usual_name(path: str) -> Optional[str]:
    """The usual name of the field at a path such as `machines/0/processes/0/numbers`, if `USUAL` has one."""
    keys = path.split("/")
    for parts, name in USUAL.items():
        last = keys[-len(parts):]
        if len(last) == len(parts) and all(p in ("*", k) for p, k in zip(parts, last)):
            return name
    return None


@functools.lru_cache
def _structs() -> dict[str, dict[str, str]]:
    return json.loads(pathlib.Path(__file__).with_name("state_fields.json").read_text(encoding="utf-8"))


@functools.lru_cache(maxsize=1000)
def descriptions(keys: frozenset[str]) -> dict[str, str]:
    """What the fields of a part of the state hold, by what `state_fields.json` says of the struct that has these fields. The
    state doesn't name its structs, so it is the one with nearly the same fields; without one there are no descriptions."""
    def likeness(of: dict[str, str]) -> float:
        return len(keys & of.keys()) / len(keys | of.keys())
    best = max(_structs().values(), key=likeness)
    return {field: text for field, text in best.items() if field in keys and text} if len(keys) > 1 and likeness(best) >= 0.8 else {}
