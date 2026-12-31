"""Which lines of which source files a debugger can stop at."""
from __future__ import annotations

import os
import pathlib
import zipfile
from typing import Iterable, Iterator, Optional

from typing import TYPE_CHECKING

from ._determino import first_lines_of, lines_of
from ._errors import NotModelled
from ._points import is_class

if TYPE_CHECKING:
    from ._points import Point
    from ._values import Call


class Sources:
    """What a program's class files say about its sources: which files, and which of their lines have code."""

    def __init__(self, files: str, roots: Iterable[str]):
        self.roots = [pathlib.Path(r) for r in roots]
        #: By the source file with the directories of its package.
        self.lines: dict[str, set[int]] = {}
        #: By the class, as `shop.Till`: its source file as above, and the first line of each of its methods.
        self.classes: dict[str, tuple[str, dict[str, int]]] = {}
        for contents in self._classes(files):
            try:
                name, source, lines = lines_of(contents)
                firsts = first_lines_of(contents)
            except NotModelled:
                continue
            # A class file with lines and without the name of its source (javac -g:lines): by the name of its class.
            source = source or (guessed(name) if lines else None)
            if source:
                package = name.rpartition("/")[0]
                file = f"{package}/{source}" if package else source
                self.lines.setdefault(file, set()).update(lines)
                # Of methods with one name, the first in the file.
                methods: dict[str, int] = {}
                for method, line in firsts:
                    methods[method] = min(line, methods.get(method, line))
                self.classes[name.replace("/", ".")] = file, methods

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

    def path_of(self, call: Call) -> Optional[str]:
        """The source file of the method that a call is of, if it is in one of the roots. A class that has lines and
        does not name its source is taken to be in the file that its outermost class names."""
        name = call.source
        if not name and call.class_name and call.line:
            package, _, own = call.class_name.replace(".", "/").rpartition("/")
            name = f"{package}/{guessed(own)}" if package else guessed(own)
        return self.path(name) if name else None


    def place(self, point: Point) -> Optional[tuple[str, int]]:
        """The source file and the line that a point is at, if it names a line or a method of one of the program's
        classes, with its package or without: `Till.pay:15`, `Till:15`, `shop.Till.pay`."""
        kind, *words = point.words
        if kind not in ("line", "method"):
            return None
        name = words[0].split("(")[0].replace("/", ".")
        for of, method in ((name, None), name.rpartition(".")[::2]):
            found = [c for c in self.classes if is_class(c, of)] if of else []
            if not found or method is None and kind == "method":
                continue
            file, methods = self.classes[min(found, key=len)]
            line = int(words[1]) if kind == "line" else methods.get(method)
            return (file, line) if line else None
        return None


def guessed(class_name: str) -> str:
    """The source file that javac takes a class from, unless the class is not a public one: `Till.java` for `shop/Till$1`."""
    return class_name.rpartition("/")[2].split("$")[0] + ".java"
