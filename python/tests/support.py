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


def is_for_windows():
    """Whether JAVA_HOME's JDK, whose system the machines have, is one for Windows."""
    try:
        with open(os.path.join(os.environ.get("JAVA_HOME", ""), "release"), encoding="utf-8") as f:
            return 'OS_NAME="Windows"' in f.read()
    except OSError:
        return False
