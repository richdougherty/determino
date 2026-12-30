"""Small programs with a fault of the well-known kinds, each beside a right variant of itself.

One script steers both: it takes the threads to the place where the fault shows. The faulty one must go wrong then, and
the right one must not. Nothing is tried at random and nothing is searched. The scripts are in cases.py.

    python3 run.py          all of them
    python3 run.py Stack    those whose names have this in them
"""
import functools
import glob
import os
import subprocess
import sys
import tempfile

from cases import CASES

import determino

HERE = os.path.dirname(os.path.abspath(__file__))


@functools.cache
def classes():
    out = tempfile.TemporaryDirectory()
    java = os.path.join(os.environ.get("JAVA_HOME", "/usr"), "bin", "javac")
    subprocess.run([java, "-g", "-nowarn", "-XDignore.symbol.file", "-XDsuppressNotes", "-d", out.name,
                    *glob.glob(f"{HERE}/java/**/*.java", recursive=True)], check=True)
    return out


@functools.cache
def waits_for_a_name(memory):
    """A world whose program is about to read which one to run."""
    world = determino.World()
    jvm = world.java(classes().name, "Runs", memory=memory)
    world.run()
    assert not jvm.main.is_gone, jvm.console
    return world


def result(case, variant):
    """What this variant of the program gives when the case's script steers it."""
    world = waits_for_a_name(case.memory).copy()
    jvm = world.machines[0]
    jvm.send_input(f"{case.program} {case.start} {variant}\n")
    jvm.main.until("Method.invoke")
    if case.threads:
        jvm.main.run_alone()
    try:
        case.steer(jvm)
    except determino.NotReached:
        if variant == case.wrong:
            raise
        # The right variant needn't have the place: it may wait for a lock, say. Then what is left goes on as it does.
    ended = world.run(max_steps=3_000_000)
    lines = [line[5:] for line in jvm.console.splitlines() if line.startswith("gave ")]
    return lines[0] if lines else jvm.console.strip() or ("goes on" if ended.reason == "limit" else "stuck")


def main(wanted=""):
    """Runs the cases with this in their names, and returns how many results were not the expected ones."""
    failures = 0
    for case in CASES:
        if wanted not in f"{case.program} {case.wrong}":
            continue
        for variant, expected in [(case.wrong, case.instead), (case.right, case.gives)]:
            got = result(case, variant)
            failures += got != expected
            print(f"{'ok ' if got == expected else 'NOT'} {case.program} {variant}, {case.steer.__name__.replace('_', ' ')}: {got}"
                  + (f"; it should be {expected}" if got != expected else ""))
    return failures


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]) > 0)
