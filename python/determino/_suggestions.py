"""What a wrong name of a method or property is answered with."""
from __future__ import annotations

import difflib
from typing import Any


class SuggestsNames:
    """Python asks `__getattr__` only for a name that a class doesn't have."""

    def __getattr__(self, name: str) -> Any:
        near = difflib.get_close_matches(name, [n for n in dir(type(self)) if not n.startswith("_")], 1)
        hint = f". Did you mean: '{near[0]}'?" if near else ""
        # With a name and no object, Python doesn't add a suggestion of its own, which would also name what is private.
        raise AttributeError(f"'{type(self).__name__}' object has no attribute '{name}'{hint}", name=name)
