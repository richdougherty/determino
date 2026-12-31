"""Worlds kept on disk so that a long startup runs only once."""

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
    from ._world import World

#: The most disk space for kept worlds. Beyond it, those not used for the longest are deleted.
MAX_BYTES = 4_000_000_000

# While `cached` runs a function: the files that it has given to worlds, each with a digest of its contents.
_inputs: Optional[dict[str, str]] = None


def note_input(path: Optional[str]) -> None:
    """Records files that a world is about to be given, a path or a class path. If they change, a kept world is out of date."""
    if _inputs is not None and path:
        for p in [path] if os.path.exists(path) else path.split(os.pathsep):
            if p:
                _inputs.setdefault(os.path.abspath(p), _content_digest(p))


def default_jdk() -> Optional[str]:
    """The JDK for a world when none is given."""
    java = shutil.which("java")
    return os.environ.get("JAVA_HOME") or (str(Path(java).resolve().parent.parent) if java else None)


def folder() -> Optional[Path]:
    """The folder where kept files are stored: DETERMINO_CACHE, or the system folder for such files. None if DETERMINO_CACHE is "off"."""
    if setting := os.environ.get("DETERMINO_CACHE") or os.environ.get("DETERMINO_KEPT"):
        return None if setting == "off" else Path(setting)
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


def _file_digest(path: Path) -> str:
    h = hashlib.blake2b(digest_size=20)
    with open(path, "rb") as f:
        while part := f.read(1 << 20):
            h.update(part)
    return h.hexdigest()


def _content_digest(path: str) -> str:
    """Of a file, or of all files in a directory with their names. A JDK is large, so its release, and its modules' size and
    time, stand for it."""
    at = Path(path)
    if (at / "lib" / "modules").is_file():
        modules = (at / "lib" / "modules").stat()
        release = at / "release"
        return _digest(release.read_bytes() if release.is_file() else b"", modules.st_size, modules.st_mtime_ns)
    if at.is_dir():
        return _digest(*((str(f.relative_to(at)), _file_digest(f)) for f in sorted(at.rglob("*")) if f.is_file()))
    return _file_digest(at) if at.is_file() else "none"


def _code_identity(code: types.CodeType) -> object:
    """What a function does, wherever in its file it stands: line numbers don't count."""
    def constant(c: object) -> object:
        if isinstance(c, types.CodeType):
            return _code_identity(c)
        # The order of a set differs between processes.
        return type(c).__name__, sorted(map(repr, c)) if isinstance(c, frozenset) else repr(c)

    return code.co_code, code.co_names, code.co_varnames, code.co_freevars, [constant(c) for c in code.co_consts]


_known_digest: Optional[str] = None


def _determino_digest() -> str:
    """Of the library itself: another build may do other steps."""
    global _known_digest
    if _known_digest is None:
        from . import _determino
        here = Path(__file__).parent
        _known_digest = _digest(_file_digest(Path(str(_determino.__file__))), *(_file_digest(f) for f in sorted(here.glob("*.py"))))
    return _known_digest


@contextlib.contextmanager
def _recording_inputs() -> Iterator[dict[str, str]]:
    """Yields what `note_input` records meanwhile. An outer recording gets it, too."""
    global _inputs
    mine: dict[str, str] = {}
    before = _inputs
    _inputs = mine
    try:
        yield mine
    finally:
        _inputs = before
        if before is not None:
            before.update(mine)


def _write_atomically(path: Path, write: Callable[[str], object]) -> None:
    """Has `write` write a new file and then renames it, so that another process finds all of it or nothing."""
    handle, name = tempfile.mkstemp(dir=path.parent, prefix="new-")
    os.close(handle)
    try:
        write(name)
        os.replace(name, path)
    except BaseException:
        os.unlink(name)
        raise


def _evict_oldest(where: Path) -> None:
    newest_first = sorted(((f.stat().st_mtime, f.stat().st_size, f) for f in where.glob("*.world")), reverse=True)
    total = 0
    for _, size, file in newest_first:
        total += size
        if total > MAX_BYTES:
            file.unlink(missing_ok=True)


def cached(make: Callable[..., World], *of: object) -> World:
    """Return the world produced by `make(*of)`. On the first call, `make(*of)` builds the world; after that, `cached` reads
    it from this computer's disk, including in other processes.

        def ready(library):
            world = determino.World()
            world.java(f"build/{library}", "Server")
            world.run(until="says ready")
            return world

        world = determino.cached(ready, "jetty")

    The world is rebuilt when any of its inputs change: determino, the JDK, the files given to `World.java` and
    `Machine.java`, the function's own code, and `of`. **Anything else it uses must be in `of`**: other functions' code, an
    external variable, or the contents of a file it reads itself. They count by their `repr`.

    A world read back from disk is in the same state as when it was saved. Its threads and machines are in
    `world.machines`; what `make` had in variables is gone. The files are stored in a cache folder, or in DETERMINO_CACHE,
    where only you can read them because they hold everything the program had in memory. Setting DETERMINO_CACHE to "off"
    keeps nothing."""
    from ._world import World
    where = folder()
    if where is None:
        return make(*of)
    where.mkdir(mode=0o700, parents=True, exist_ok=True)
    key = _digest(_determino_digest(), make.__module__, make.__qualname__, _code_identity(make.__code__), make.__defaults__,
                  sorted((make.__kwdefaults__ or {}).items()),
                  [repr(o) for o in of], default_jdk())
    # Which files the function reads is known only once it has run. So there are two steps: the key leads to the list of
    # files, and the key with the contents of these leads to the world.
    list_of_files = where / f"{key}.files"

    def world_file(files: dict[str, str]) -> Path:
        return where / f"{_digest(key, sorted(files.items()))}.world"

    with contextlib.suppress(OSError, ValueError):
        paths = json.loads(list_of_files.read_text(encoding="utf-8"))
        path = world_file({p: _content_digest(p) for p in paths})
        world = World.load(str(path))
        os.utime(path)
        for p in paths:
            note_input(p)
        return world
    with _recording_inputs() as files:
        world = make(*of)
    # One that changed meanwhile isn't kept: nobody knows which of its contents the world has.
    if all(_content_digest(p) == contents for p, contents in files.items()):
        _write_atomically(world_file(files), world.save)
        _write_atomically(list_of_files, lambda new: Path(new).write_text(json.dumps(sorted(files)), encoding="utf-8"))
        _evict_oldest(where)
    return world


#: Its name before 0.109.
kept = cached
