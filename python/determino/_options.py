"""What the commands `determino` and `determino-java` have in common."""
from __future__ import annotations

import argparse
import io
import sys


def add_machine_options(parser: argparse.ArgumentParser) -> None:
    """The options for the machine and its JVM."""
    parser.add_argument("--memory", default="plain", help="memory model controlling allowed load/store reorderings: plain, x86, arm, and others")
    parser.add_argument("--jdk", help="path to a JDK (21 or newer); defaults to JAVA_HOME")
    parser.add_argument("--jvm", default="hotspot", help="JVM implementation rules: hotspot, openj9, or art for Android's class library")
    parser.add_argument("--seed", type=int, help="seed for random numbers, identity hash codes, and similar values")


def print_any_letter() -> None:
    """A program can print letters that the console here doesn't have, as those of Windows often don't: escapes stand for them."""
    for out in (sys.stdout, sys.stderr):
        if isinstance(out, io.TextIOWrapper):
            out.reconfigure(errors="backslashreplace")
