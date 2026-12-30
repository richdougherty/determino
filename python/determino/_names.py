"""The classes, fields and methods that a point can name, so that a wrong name is an error with the names near it."""
from __future__ import annotations

import difflib
import io
import zipfile
from typing import Iterable, Iterator, NamedTuple, Optional

from ._determino import members_of
from ._errors import NotModelled
from ._expressions import Refused
from ._points import Point
from ._process import Process

#: Classes of these packages are the JDK's: there are too many of them to name as near matches.
JDK = ("java.", "javax.", "jdk.", "sun.", "com.sun.")
PRIMITIVES = ("boolean", "byte", "char", "short", "int", "long", "float", "double")


class Members(NamedTuple):
    """A class and what it declares. `is_whole`: the fields of the classes above it are among them."""
    name: str
    fields: frozenset[str]
    methods: frozenset[str]
    is_whole: bool


def near(wrong: str, names: Iterable[str]) -> str:
    """`; near matches: a, b`; or all the names, if there are few and none is near; or nothing."""
    names = sorted(set(names))
    found = difflib.get_close_matches(wrong, names, n=3, cutoff=0.5)
    if found:
        return f"; near matches: {', '.join(found)}"
    return f"; there are: {', '.join(names)}" if 0 < len(names) <= 8 else ""


def is_class(name: str, wanted: str) -> bool:
    """`java.util.Map$Entry` is `java.util.Map$Entry`, `Map$Entry` and `Entry`."""
    return name == wanted or name.endswith(("." + wanted, "$" + wanted))


class Names:
    """What a machine's class files declare, read once, and what a process has loaded."""

    def __init__(self) -> None:
        self._files: Optional[dict[str, tuple[str, frozenset[str], frozenset[str]]]] = None
        #: What was let through unchecked, for whoever asked to be told.
        self.notes: list[str] = []

    def files(self, process: Process) -> dict[str, tuple[str, frozenset[str], frozenset[str]]]:
        """Of each class file on the machine's disk, and in its JAR files: the class above, the fields and the methods."""
        if self._files is None:
            self._files = {}
            for contents in self._class_files(process):
                try:
                    name, above, fields, methods = members_of(contents)
                except NotModelled:
                    continue
                self._files[name.replace("/", ".")] = (above.replace("/", "."), frozenset(fields), frozenset(methods))
        return self._files

    @staticmethod
    def _class_files(process: Process) -> Iterator[bytes]:
        machine = process.machine
        for path in machine.files:
            if path.endswith(".class"):
                yield machine.read_file(path) or b""
            elif path.endswith(".jar"):
                try:
                    with zipfile.ZipFile(io.BytesIO(machine.read_file(path) or b"")) as z:
                        yield from (z.read(n) for n in z.namelist() if n.endswith(".class"))
                except zipfile.BadZipFile:
                    continue

    def all_classes(self, process: Process) -> set[str]:
        return {*self.files(process), *process._world._native.class_names(process._id)}

    def classes(self, process: Process, wanted: str) -> list[Members]:
        """The classes of this name, with their package or without: the loaded ones, or else those of the class files."""
        found = [Members(name, frozenset(fields), frozenset(methods), True)
                 for name, fields, methods in process._world._native.members(process._id, wanted)]
        if found:
            return found
        files = self.files(process)
        for name, (above, fields, methods) in files.items():
            if is_class(name, wanted):
                # Up to the first class that has no file here: what it declares isn't known.
                while above in files:
                    above, more, _ = files[above]
                    fields |= more
                found.append(Members(name, fields, methods, above in ("java.lang.Object", "")))
        return found

    def check_class(self, process: Process, wanted: str) -> list[Members]:
        """The classes of this name. None of a JDK class that is not loaded yet, which is noted; of any other unknown
        name, Refused."""
        wanted = wanted.replace("/", ".")
        found = self.classes(process, wanted)
        known = self.all_classes(process)
        if found or not known:
            return found
        if jdk := process._world._native.jdk_classes(process.machine.number, wanted):
            self.notes.append(f"{jdk[0]} is not loaded yet: its fields and methods are not checked")
            return found
        simple = {n.rpartition(".")[2] for n in known}
        programs = [n for n in known if not n.startswith(JDK)]
        raise Refused(f"class {wanted} is not loaded or on the class path{near(wanted, [*simple, *programs])}")

    def check_member(self, process: Process, class_name: str, member: str, kind: str) -> None:
        """`kind` is field or method. Refused if the classes of this name are known and none has it."""
        found = self.check_class(process, class_name)
        has = [m for m in found if member in (m.fields if kind == "field" else m.methods)]
        if has or not found or kind == "field" and not all(m.is_whole for m in found):
            return
        names = {n for m in found for n in (m.fields if kind == "field" else m.methods)}
        other = {n for m in found for n in (m.methods if kind == "field" else m.fields)}
        hint = ""
        if member in other:
            hint = f"; it is a {'method' if kind == 'field' else 'field'}"
            hint += f": `watch {class_name}.{member}` stops before each write of it" if kind == "method" else ""
        raise Refused(f"{found[0].name} has no {kind} {member}{hint}{near(member, names)}")

    def check(self, process: Process, point: Point) -> None:
        """Refused if the point names a class, a field or a method that is not there."""
        kind, *words = point.words
        if kind in ("method", "instruction", "returns"):
            # With who called it, both are methods.
            for name in words[:1] + (words[2:3] if kind == "method" else []):
                class_name, _, method = name.partition("(")[0].rpartition(".")
                self.check_member(process, class_name, method, "method")
        elif kind in ("throws", "blocks") and words:
            self.check_named(process, words[0])
        elif kind == "line":
            class_name, _, method = words[0].rpartition(".")
            if not self.classes(process, words[0].replace("/", ".")) and class_name and method[:1].islower():
                self.check_member(process, class_name, method, "method")
            else:
                self.check_class(process, words[0])
        elif kind == "new":
            self.check_named(process, words[0].removesuffix("[]"))
        elif kind == "place":
            name = words[0].split("@")[0]
            is_object = name.endswith("[]") or "@" in words[0] or words[1] in LOCKS
            if is_object or not words[1] and self.classes(process, name.replace("/", ".")):
                self.check_named(process, name.removesuffix("[]"))
            else:
                class_name, _, field = name.rpartition(".")
                self.check_member(process, class_name, field, "field")

    def check_named(self, process: Process, name: str) -> None:
        if name.removesuffix("[]") not in PRIMITIVES and " of loader " not in name:
            self.check_class(process, name)


#: The kinds of step that are about an object or a class, not about a field.
LOCKS = ("lock", "try lock", "unlock", "wait", "woken", "again", "try again", "notify")
