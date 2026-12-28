"""One memory location as each thread sees it."""

from __future__ import annotations

from typing import TYPE_CHECKING, Union

from ._thread import Thread

if TYPE_CHECKING:
    from ._process import _ProcessBase


class View:
    """How one thread currently sees a location in memory.

    may_load: values its next load may return, newest first. Nothing: it has to wait for its own stores.
    on_its_way: its own stores to this location that no other thread can see yet, oldest first. None: not known yet, as it
        depends on a load that is not done."""

    def __init__(self, process: _ProcessBase, thread: tuple[int, int, int], may_load: list, on_its_way: list):
        self.thread = Thread(process._world, thread)
        self.may_load = [process._from_native(v) for v in may_load]
        self.on_its_way = [None if v is None else process._from_native(v) for v in on_its_way]

    def __repr__(self) -> str:
        stores = f", on its way {self.on_its_way}" if self.on_its_way else ""
        return f"<{self.thread.name}: may load {self.may_load}{stores}>"


class Views:
    """A field or array element as held in `in_memory`, and as seen by each thread: `views["reader"].may_load`. A load is
    taken to match the field's kind (plain or volatile) by a thread that has long known where the object is."""

    def __init__(self, name: str, is_volatile: bool, in_memory: object, threads: list[View]):
        self.name, self.is_volatile, self.in_memory, self.threads = name, is_volatile, in_memory, threads

    def __getitem__(self, thread: Union[Thread, str]) -> View:
        for v in self.threads:
            if thread in (v.thread, v.thread.name):
                return v
        raise KeyError(thread)

    def __repr__(self) -> str:
        return f"<{self.name}: {self.in_memory!r}, {self.threads}>"
