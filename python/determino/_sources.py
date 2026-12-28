"""Which lines of which source files a debugger can stop at."""
from __future__ import annotations

import os
import pathlib
import zipfile
from typing import Iterable, Iterator, Optional

from ._determino import lines_of
from ._errors import NotModelled


class Sources:
    """What a program's class files say about its sources: which files, and which of their lines have code."""

    def __init__(self, files: str, roots: Iterable[str]):
        self.roots = [pathlib.Path(r) for r in roots]
        #: By the source file with the directories of its package.
        self.lines: dict[str, set[int]] = {}
        for contents in self._classes(files):
            try:
                name, source, lines = lines_of(contents)
            except NotModelled:
                continue
            if source:
                package = name.rpartition("/")[0]
                self.lines.setdefault(f"{package}/{source}" if package else source, set()).update(lines)

    @staticmethod
    def _classes(files: str) -> Iterator[bytes]:
        for part in filter(None, files.split(os.pathsep)):
            path = pathlib.Path(part)
            if path.is_dir():
                for f in sorted(path.rglob("*.class")):
                    yield f.read_bytes()
                jars = sorted(path.rglob("*.jar"))
            else:
                jars = [path]
            for jar in jars:
                with zipfile.ZipFile(jar) as z:
                    for name in z.namelist():
                        if name.endswith(".class"):
                            yield z.read(name)

    def named(self, path: str) -> Optional[str]:
        """The program's name for a client's file: the longest name that the path ends with."""
        path = path.replace("\\", "/")
        found = [name for name in self.lines if path == name or path.endswith("/" + name)]
        return max(found, key=len, default=None)

    def line(self, name: str, line: int) -> Optional[int]:
        """This line, or the next that has code."""
        return min((n for n in self.lines.get(name, ()) if n >= line), default=None)

    def path(self, name: str) -> Optional[str]:
        return next((str(r / name) for r in self.roots if (r / name).is_file()), None)
