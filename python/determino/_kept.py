"""Worlds that are kept on the disk, so that a long start is done once."""

from __future__ import annotations

import contextlib
import hashlib
import json
import os
import shutil
import sys
import tempfile
import types
from pathlib import Path
from typing import TYPE_CHECKING, Callable, Iterator, Optional

if TYPE_CHECKING:
    from . import World

#: So many bytes of them at most. Those that weren't used for the longest go first.
ROOM = 4_000_000_000

# What the function that is running gave to a world from the disk of this computer, and what was in it.
_reads: Optional[dict[str, str]] = None


def reads(path: Optional[str]) -> None:
    """A world is about to be given these files: whoever keeps it has to know."""
    if _reads is not None and path:
        for p in [path] if os.path.exists(path) else path.split(os.pathsep):
            if p:
                _reads.setdefault(os.path.abspath(p), _contents(p))


def jdk_here() -> Optional[str]:
    """The JDK of a world that isn't told of one."""
    java = shutil.which("java")
    return os.environ.get("JAVA_HOME") or (str(Path(java).resolve().parent.parent) if java else None)


def folder() -> Optional[Path]:
    """Where they are: DETERMINO_KEPT, or a folder where this system has such things. None if it says "off"."""
    if said := os.environ.get("DETERMINO_KEPT"):
        return None if said == "off" else Path(said)
    if sys.platform == "win32":
        return Path(os.environ.get("LOCALAPPDATA", Path.home() / "AppData" / "Local")) / "determino"
    if sys.platform == "darwin":
        return Path.home() / "Library" / "Caches" / "determino"
    return Path(os.environ.get("XDG_CACHE_HOME") or Path.home() / ".cache") / "determino"


def _digest(*parts: object) -> str:
    h = hashlib.blake2b(digest_size=20)
    for p in parts:
        part = p if isinstance(p, bytes) else repr(p).encode()
        h.update(b"%d:" % len(part) + part)
    return h.hexdigest()


def _file(path: Path) -> str:
    h = hashlib.blake2b(digest_size=20)
    with open(path, "rb") as f:
        while part := f.read(1 << 20):
            h.update(part)
    return h.hexdigest()


def _contents(path: str) -> str:
    """Of a file, or of all files in a directory with their names. Of a JDK: which it is."""
    of = Path(path)
    if (of / "lib" / "modules").is_file():
        modules = (of / "lib" / "modules").stat()
        release = of / "release"
        return _digest(release.read_bytes() if release.is_file() else b"", modules.st_size, modules.st_mtime_ns)
    if of.is_dir():
        return _digest(*((str(f.relative_to(of)), _file(f)) for f in sorted(of.rglob("*")) if f.is_file()))
    return _file(of) if of.is_file() else "none"


def _code(of: types.CodeType) -> object:
    """What a function does, wherever in its file it stands."""
    kept = [_code(c) if isinstance(c, types.CodeType) else (type(c).__name__, sorted(map(repr, c)) if isinstance(c, frozenset) else repr(c))
            for c in of.co_consts]
    return of.co_code, of.co_names, of.co_varnames, of.co_freevars, kept


_this: Optional[str] = None


def _this_determino() -> str:
    """Another build may do other steps."""
    global _this
    if _this is None:
        from . import _determino
        here = Path(__file__).parent
        _this = _digest(_file(Path(str(_determino.__file__))), *(_file(f) for f in sorted(here.glob("*.py"))))
    return _this


@contextlib.contextmanager
def _seeing() -> Iterator[dict[str, str]]:
    global _reads
    mine: dict[str, str] = {}
    before = _reads
    _reads = mine
    try:
        yield mine
    finally:
        _reads = before
        if before is not None:
            before.update(mine)


def _writes(path: Path, write: Callable[[str], None]) -> None:
    """Another process that looks for it finds all of it or nothing."""
    handle, name = tempfile.mkstemp(dir=path.parent, prefix="new-")
    os.close(handle)
    try:
        write(name)
        os.replace(name, path)
    except BaseException:
        os.unlink(name)
        raise


def _makes_room(where: Path) -> None:
    all = sorted(((f.stat().st_mtime, f.stat().st_size, f) for f in where.glob("*.world")), reverse=True)
    size = 0
    for _, bytes, f in all:
        size += bytes
        if size > ROOM:
            f.unlink(missing_ok=True)


def kept(make: Callable[..., World], *of: object) -> World:
    """The world that `make(*of)` gives. The first time it is made; from then on it is read from this computer's disk, also
    by other processes.

        def ready(library):
            world = determino.World()
            world.java(f"build/{library}", "Server")
            world.run(until="says ready")
            return world

        world = determino.kept(ready, "jetty")

    It is made anew when anything has changed that it came from: determino, the JDK, the files that `World.java` and
    `Machine.java` were given, what the function itself says, and `of`. **What else it uses has to be in `of`**: other functions'
    code, a variable from outside, the contents of a file that it reads itself. They count by their `repr`.

    A world that is read back stands where it stood. Its threads and machines are in `world.machines`; what `make` had in
    variables is gone. The files are in a folder for caches, or in DETERMINO_KEPT, where only you can read them, as they hold
    all that the program had in memory. "off" there keeps nothing."""
    from . import World
    where = folder()
    if where is None:
        return make(*of)
    where.mkdir(mode=0o700, parents=True, exist_ok=True)
    key = _digest(_this_determino(), make.__module__, make.__qualname__, _code(make.__code__), make.__defaults__,
                  [repr(o) for o in of], jdk_here())
    list_of_files = where / f"{key}.files"

    def name(files: dict[str, str]) -> Path:
        return where / f"{_digest(key, sorted(files.items()))}.world"

    with contextlib.suppress(OSError, ValueError):
        path = name({p: _contents(p) for p in json.loads(list_of_files.read_text(encoding="utf-8"))})
        world = World.load(str(path))
        os.utime(path)
        for p in json.loads(list_of_files.read_text(encoding="utf-8")):
            reads(p)
        return world
    with _seeing() as files:
        world = make(*of)
    # One that changed meanwhile isn't kept: nobody knows which of its contents the world has.
    if all(_contents(p) == contents for p, contents in files.items()):
        _writes(name(files), world.save)
        _writes(list_of_files, lambda to: Path(to).write_text(json.dumps(sorted(files)), encoding="utf-8") and None)
        _makes_room(where)
    return world
