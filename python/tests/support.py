"""What several test files use. It makes the library in this repository the one that `import determino` finds, so a test file
imports it first."""
import os
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
LIBRARY = ROOT / "python"
#: The programs that the tests run, and their class files.
GUESTS = ROOT / "tests" / "guests"
CLASSES = str(GUESTS / "classes")

sys.path.insert(0, str(LIBRARY))

import determino  # noqa: E402


def environment(**more):
    """For a program that a test starts, which has to find the library, too."""
    return {**os.environ, "PYTHONPATH": str(LIBRARY), **more}


def world(main, **options):
    """A world with a machine that runs one of the guests, and that machine."""
    w = determino.World()
    return w, w.java(CLASSES, main, **options)


def said(machine):
    """Its console. With a JDK for Windows it is a Windows machine, and lines end as they do there."""
    return machine.console.replace("\r\n", "\n")


def is_for(system):
    """Whether JAVA_HOME's JDK, whose system the machines have, is one for this system."""
    try:
        with open(os.path.join(os.environ.get("JAVA_HOME", ""), "release"), encoding="utf-8") as f:
            return f'OS_NAME="{system}"' in f.read()
    except OSError:
        return False


def is_for_windows():
    """Whether JAVA_HOME's JDK, whose system the machines have, is one for Windows."""
    return is_for("Windows")


def is_for_linux():
    """Whether JAVA_HOME's JDK, whose system the machines have, is one for Linux: OpenJ9 and 32 bits need that."""
    return is_for("Linux")


def temporary_directory():
    """The path of /tmp in a listing of files: macOS has a link there."""
    return "/private/tmp" if is_for("Darwin") else "/tmp"
