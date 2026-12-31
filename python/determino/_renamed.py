"""Methods that have another name since 0.92: who asks for the old one is told the new one."""
from __future__ import annotations

import difflib
from typing import Any

NAMES = {
    # World
    "cut": "disconnect", "mend": "reconnect", "rest": "stop_reason", "waits": "thread_states", "same_as": "state_equals", "follow": "replay",
    # Machine
    "settle": "flush_stores", "tick": "advance_time", "type": "send_input", "says": "outputs", "put": "write_file", "file": "read_file",
    # Process
    "in_order": "sequentially_consistent", "quick": "fast_forward", "would_clear": "clearable_references",
    # Thread and View
    "alone": "run_alone", "put_off": "defer", "high_first": "access_high_first", "element_first": "access_element_first",
    "partly": "step_io", "short": "short_io", "wake": "spurious_wakeup", "forget": "clear_local", "dead_locals": "dead_locals", "inside": "on_stack",
    "on_its_way": "pending_stores",
}


#: The same, with the version since which they have it.
LATER = {
    "partial_io": ("step_io", "0.108"),
    # A played server
    "owes": ("pending_reply", "0.109"), "turns": ("exchanges", "0.109"), "turn_asking": ("exchange_containing", "0.109"),
}


class Renamed:
    """Python asks `__getattr__` only for a name that a class doesn't have."""

    def __getattr__(self, name: str) -> Any:
        new, since = LATER.get(name) or (NAMES.get(name), "0.92")
        if new and hasattr(type(self), new):
            hint = f"; it is named '{new}' since {since}"
        else:
            near = difflib.get_close_matches(name, [n for n in dir(type(self)) if not n.startswith("_")], 1)
            hint = f". Did you mean: '{near[0]}'?" if near else ""
        # With a name and no object, Python doesn't add a suggestion of its own, which would also name what is private.
        raise AttributeError(f"'{type(self).__name__}' object has no attribute '{name}'{hint}", name=name)
