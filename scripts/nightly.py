#!/usr/bin/env python3
"""The longer tests, as .github/workflows/nightly.yml runs them each night.

  nightly.py build NAME       compiles the tests into NAME.tar, for another computer of the same kind
  nightly.py PART [WORD]      runs one part of the tests that are in tests.tar

MINUTES in the environment: how long the part goes on that takes as many programs as it has time for.

The parts are the functions below that have `part` before them. SEED in the environment is where random numbers begin."""
import concurrent.futures
import json
import os
import pathlib
import subprocess
import sys
import tarfile
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
SEED = int(os.environ.get("SEED") or 1)
PARTS = {}
MINUTES = float(os.environ.get("MINUTES") or 40)


def part(f):
    PARTS[f.__name__.replace("_", "-")] = f
    return f


def run(*command, **more):
    """`more`: the environment's."""
    print("$", *(f"{k}={v}" for k, v in more.items()), *command, flush=True)
    subprocess.run([str(c) for c in command], cwd=ROOT, check=True, env={**os.environ, **{k: str(v) for k, v in more.items()}})


def build(name):
    command = ["cargo", "test", "--profile", "quick", "--locked", "--no-run", "--message-format", "json"]
    command += ["--lib", "--tests", "--bench", "speed"]
    out = subprocess.run(command, cwd=ROOT, check=True, stdout=subprocess.PIPE, text=True).stdout
    with tarfile.open(ROOT / f"{name}.tar", "w") as tar:
        for line in out.splitlines():
            made = json.loads(line)
            if made.get("executable") and made["reason"] == "compiler-artifact":
                subprocess.run(["strip", "--strip-debug", made["executable"]], check=True)
                tar.add(made["executable"], "target/built/" + made["target"]["name"])


def unpack():
    if not (ROOT / "target/built").is_dir():
        with tarfile.open(ROOT / "tests.tar") as tar:
            tar.extractall(ROOT, filter="data")


def test(name, *words, **more):
    unpack()
    run(ROOT / "target/built" / name, *words, **more)


@part
def raceless(memory):
    at = ROOT / "target" / "raceless"
    at.mkdir(parents=True, exist_ok=True)
    source = at / "Raceless.java"
    count = 400
    with open(source, "w") as f:
        subprocess.run([sys.executable, ROOT / "scripts/raceless_programs.py", str(count), str(SEED)], check=True, stdout=f)
    run("javac", "-g", "-d", at / "classes", ROOT / "tests/guests/Shapes.java", source)
    unpack()
    # Some programs take a second and some take minutes: as many as there is time for, a few at once.
    end = time.monotonic() + 60 * MINUTES

    def some(first):
        if time.monotonic() > end:
            return 0
        test("raceless", "compiled_code_shows_nothing", "--nocapture", RACELESS_CLASSES=at / "classes",
             RACELESS=f"{first}..{first + 4}", RACELESS_MEMORY=memory, RACELESS_WAYS=4)
        return 4

    with concurrent.futures.ThreadPoolExecutor(os.cpu_count()) as pool:
        print(sum(pool.map(some, range(0, count, 4))), "programs, on", memory)


@part
def orders():
    test("worlds", "mixed", SEEDS=12, FIRST=1000 * SEED)


@part
def compiler():
    test("compiler", "gives_one_thread", TIMES=600, FIRST=SEED)


@part
def whole_programs():
    test("compiler", "whole_programs", SEEDS=12, FIRST=SEED)


@part
def speed():
    test("speed")


if __name__ == "__main__":
    what, *words = sys.argv[1:]
    build(*words) if what == "build" else PARTS[what](*words)
