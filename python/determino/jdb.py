"""Java's debugging protocol for a world: the JDK's `jdb` starts on it, or an IDE connects to it."""
from __future__ import annotations

import os
import pathlib
import shutil
import subprocess
import sys

from . import World
from ._determino import Listener


def tool(jdk: str | None) -> str:
    """The `jdb` from this JDK, from JAVA_HOME, or the one that the shell finds."""
    for home in filter(None, [jdk, os.environ.get("JAVA_HOME")]):
        for name in ("jdb", "jdb.exe"):
            path = pathlib.Path(home, "bin", name)
            if path.exists():
                return str(path)
    found = shutil.which("jdb")
    if not found:
        raise ValueError("there is no jdb: say with --jdk where a JDK is, not only a Java runtime")
    return found


def listens(world: World, port: int) -> int:
    """Waits for a debugger on this port and runs the program under it. Returns the program's exit status."""
    listener = Listener(port)
    print(f"Listening for transport dt_socket at address: {listener.port}", flush=True)
    return listener.runs(world._w, True)


def runs(world: World, jdk: str | None, source: str | None) -> int:
    """The JDK's `jdb` uses the terminal and debugs the program."""
    listener = Listener(0)
    command = [tool(jdk), *(["-sourcepath", source] if source else []), "-attach", str(listener.port)]
    with subprocess.Popen(command) as jdb:
        try:
            return listener.runs(world._w, False)
        finally:
            jdb.wait()


def main() -> int:
    from .debugger import main as debugger
    return debugger(["--jdb", *sys.argv[1:]])
