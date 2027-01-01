#!/usr/bin/env python3
"""Runs a small program for each library in tests/libraries, on a real JVM and in determino, and compares what they print.

  library_programs.py [--jdk JAVA_HOME] [--part 1/3] [--jobs 3] [--twice] [NAME...]

It needs Maven and determino's Python package. Libraries and results go to target/libraries. --jdk may be HotSpot or a Semeru (OpenJ9),
version 21 or 25; the default is JAVA_HOME's. The exit status is 1 if a program differs. The nightly workflow runs all of them.
With --twice each runs in determino a second time, which has to print the same bytes after the same number of steps."""
from __future__ import annotations

import argparse
import concurrent.futures
import os
import pathlib
import re
import shutil
import subprocess
import sys
import time
import zipfile
from typing import NamedTuple

ROOT = pathlib.Path(__file__).resolve().parent.parent
PROGRAMS = ROOT / "tests" / "libraries"
AT = ROOT / "target" / "libraries"
#: The documentation of these asks for the options.
OPENS = {"Agrona": ["jdk.internal.misc"], "Aerons": ["jdk.internal.misc", "sun.nio.ch"]}
#: Checking a signed jar takes thousands of millions of steps, nearly all in digests. This program keeps its signatures, so that the check runs too.
SIGNED = "BouncyCastle"
COMPILERS = {".kt": ("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.0.21", "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"),
             ".scala": ("org.scala-lang:scala3-compiler_3:3.3.4", "dotty.tools.dotc.Main")}
#: Seconds that a program may take, on a real JVM and in determino.
REAL_LIMIT, LIMIT = 120, 1500
#: What differs from run to run in the libraries' log lines.
VARIES = [(r"\b(\w{3} \d{1,2}, \d{4},? \d{1,2}:\d\d:\d\d\s[AP]M|\d{4}-\d\d-\d\d[ T]\d\d:\d\d:\d\d([.,]\d+)?Z?|\d\d:\d\d:\d\d[.,]\d{3})", "TIME"),
          (r"\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b", "UUID")]

#: What these log besides depends on the order of their threads, which a real JVM doesn't fix: the lines of the real one's standard output
#: have to be among determino's. In determino the order is fixed, so these always run twice there.
LOG_BY_THREAD_ORDER = {"JeroMq"}


class Program(NamedTuple):
    name: str
    needs: list[str]
    main: str

    @property
    def folder(self) -> pathlib.Path:
        return AT / "programs" / self.name

    @property
    def source(self) -> pathlib.Path:
        return next((PROGRAMS / "programs").glob(self.name + ".*"))

    @property
    def options(self) -> list[str]:
        return [f"--add-opens=java.base/{package}=ALL-UNNAMED" for package in OPENS.get(self.name, [])]


class Result(NamedTuple):
    program: str
    #: "same", or what is wrong.
    how: str
    real: float = 0
    ours: float = 0
    steps: int = 0


def programs() -> list[Program]:
    found = []
    for line in (PROGRAMS / "libraries.txt").read_text(encoding="utf-8").splitlines():
        if not line.startswith("#"):
            name, needs, main = (line.split("|") + [""])[:3]
            found.append(Program(name.strip(), needs.split(), main.strip() or name.strip()))
    return found


def fetch(name: str, needs: list[str], to: pathlib.Path) -> None:
    """Has Maven put these and what they need in turn into a directory."""
    if (to / "complete").exists():
        return
    to.mkdir(parents=True, exist_ok=True)
    parts = [need.split(":") for need in needs]
    listed = "".join(f"<dependency><groupId>{g}</groupId><artifactId>{a}</artifactId><version>{v}</version></dependency>" for g, a, v in parts)
    pom = to / "pom.xml"
    pom.write_text(f"<project><modelVersion>4.0.0</modelVersion><groupId>libraries</groupId><artifactId>{name}</artifactId><version>1</version>"
                   f"<dependencies>{listed}</dependencies></project>", encoding="utf-8")
    command = [shutil.which("mvn") or "mvn", "-q", "-B", "-Dmaven.artifact.threads=2", "-f", str(pom), "dependency:copy-dependencies", "-DincludeScope=runtime",
               f"-DoutputDirectory={to}"]
    for wait in (30, 120, 300, 0):
        done = subprocess.run(command, capture_output=True, text=True)
        if done.returncode == 0:
            (to / "complete").touch()
            return
        # Maven Central limits how much it sends in a while.
        time.sleep(wait)
    raise RuntimeError(f"cannot fetch {name}: {done.stdout[-400:]}")


def without_signatures(jar: pathlib.Path) -> None:
    with zipfile.ZipFile(jar) as old:
        if not any(re.fullmatch(r"META-INF/[^/]*\.SF", n) for n in old.namelist()):
            return
        with zipfile.ZipFile(jar.with_suffix(".new"), "w", zipfile.ZIP_DEFLATED) as new:
            for entry in old.infolist():
                if not re.fullmatch(r"META-INF/[^/]*\.(SF|DSA|RSA|EC)", entry.filename):
                    new.writestr(entry, old.read(entry))
    jar.with_suffix(".new").replace(jar)


def compile_one(p: Program, javac_home: str) -> None:
    if (p.folder / "complete").exists():
        return
    lib = p.folder / "lib"
    fetch(p.name, p.needs, lib)
    if p.name != SIGNED:
        for jar in lib.glob("*.jar"):
            without_signatures(jar)
    if p.name == "MockSubclass":
        # This maker of mocks needs no agent.
        plugins = p.folder / "mockito-extensions"
        plugins.mkdir(exist_ok=True)
        (plugins / "org.mockito.plugins.MockMaker").write_text("mock-maker-subclass\n")
        (plugins / "org.mockito.plugins.MemberAccessor").write_text("member-accessor-reflection\n")
    jars = os.pathsep.join(map(str, sorted(lib.glob("*.jar"))))
    java = os.path.join(javac_home, "bin", "java")
    if p.source.suffix == ".java":
        command = [os.path.join(javac_home, "bin", "javac"), "-nowarn", "-proc:none", "--release", "21", "-sourcepath", str(p.source.parent), "-cp", jars]
    else:
        needs, main = COMPILERS[p.source.suffix]
        compiler = AT / "compilers" / p.source.suffix[1:]
        fetch(compiler.name, [needs], compiler)
        more = ["-no-stdlib", "-no-reflect", "-jvm-target", "21", "-cp"] if p.source.suffix == ".kt" else ["-classpath"]
        command = [java, "-cp", os.path.join(str(compiler), "*"), main, *more, jars]
    done = subprocess.run([*command, "-d", str(p.folder), str(p.source)], capture_output=True, text=True)
    if done.returncode:
        raise RuntimeError(f"{p.name} doesn't compile: {(done.stdout + done.stderr)[-1500:]}")
    (p.folder / "complete").touch()


def lines_of(text: str) -> list[str]:
    for pattern, name in VARIES:
        text = re.sub(pattern, name, text)
    return [line for line in text.splitlines() if not line.startswith("WARNING: ")]


def in_determino(name: str, jdk: str) -> None:
    """Prints the console; the steps go to stderr."""
    import determino

    p = next(p for p in programs() if p.name == name)
    path = ",".join([".", *sorted(f"lib/{jar.name}" for jar in (p.folder / "lib").glob("*.jar"))])
    is_openj9 = "OpenJ9" in (pathlib.Path(jdk) / "release").read_text(encoding="utf-8")
    world = determino.World()
    # Time goes by in each step: some programs loop until a clock has moved.
    machine = world.java(str(p.folder), p.main, class_path=path, jdk=jdk, options=p.options, pace=10, jvm="openj9" if is_openj9 else "hotspot")
    steps, why = 0, ""
    try:
        while machine.status is None:
            ended = world.run(max_steps=50_000_000, seconds=3600)
            steps += ended.steps
            if ended.reason not in ("limit", "time"):
                why = str(ended)
                break
    except determino.NotModelled as e:
        why = f"not modelled: {e}"
    sys.stdout.buffer.write(machine.console.encode())
    print(f"#steps {steps} {why}", file=sys.stderr)


def compare(p: Program, jdk: str, label: str, twice: bool = False) -> Result:
    if not (p.folder / "complete").exists():
        return Result(p.name, "doesn't compile, see above")
    out = AT / label
    out.mkdir(parents=True, exist_ok=True)
    environment = {**os.environ, "LC_ALL": "C.UTF-8"}
    for name in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS"):
        environment.pop(name, None)
    path = os.pathsep.join([".", *sorted(f"lib/{jar.name}" for jar in (p.folder / "lib").glob("*.jar"))])
    at = time.monotonic()
    # Each run begins with the same files.
    run_in = out / p.name
    shutil.rmtree(run_in, ignore_errors=True)
    shutil.copytree(p.folder, run_in)
    try:
        real = subprocess.run([os.path.join(jdk, "bin", "java"), *p.options, "-cp", path, p.main], cwd=run_in, env=environment, capture_output=True,
                              text=True, encoding="utf-8", stdin=subprocess.DEVNULL, timeout=REAL_LIMIT)
    except subprocess.TimeoutExpired:
        return Result(p.name, "the real JVM doesn't end")
    finally:
        shutil.rmtree(run_in, ignore_errors=True)
    between = time.monotonic()
    def run_ours() -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, __file__, "--jdk", jdk, "--in-determino", p.name], env=environment, capture_output=True, text=True,
                              encoding="utf-8", stdin=subprocess.DEVNULL, timeout=LIMIT)

    is_free = p.name in LOG_BY_THREAD_ORDER
    try:
        ours = run_ours()
        again = run_ours() if twice or is_free else ours
    except subprocess.TimeoutExpired:
        return Result(p.name, f"doesn't end in {LIMIT} s", between - at)
    end = time.monotonic()
    (out / f"{p.name}.real.txt").write_text(real.stdout + real.stderr, encoding="utf-8")
    (out / f"{p.name}.txt").write_text(ours.stdout + ours.stderr, encoding="utf-8")
    said = re.search(r"^#steps (\d+) ?(.*)", ours.stderr, re.M)
    if not said:
        return Result(p.name, f"determino failed: {ours.stderr[-600:]}", between - at, end - between)
    steps, why = int(said[1]), said[2]
    if (again.stdout, again.stderr) != (ours.stdout, ours.stderr):
        (out / f"{p.name}.again.txt").write_text(again.stdout + again.stderr, encoding="utf-8")
        return Result(p.name, "a second run in determino differs from the first", between - at, end - between, steps)
    errors = set(lines_of(real.stderr))
    want = lines_of(real.stdout)
    # A machine's console has both streams.
    got = [line for line in lines_of(ours.stdout) if line not in errors]
    rest = iter(got)
    if got == want or is_free and all(line in rest for line in want):
        return Result(p.name, "same", between - at, end - between, steps)
    first = next((f"{a!r} instead of {b!r}" for a, b in zip(got + [""] * len(want), want + [""] * len(got)) if a != b), "")
    return Result(p.name, f"{why}; prints {first}".lstrip("; "), between - at, end - between, steps)


def main() -> int:
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("--jdk", default=os.environ.get("JAVA_HOME"), help="the JDK to compare with and to run")
    a.add_argument("--compile-with", default=os.environ.get("JAVA_HOME"), help="the JDK that compiles; Kotlin's compiler can't run on 25")
    a.add_argument("--part", default="1/1", help="2/3: the second of three parts, each about the same number of programs")
    a.add_argument("--jobs", type=int, default=3, help="programs at a time")
    a.add_argument("--twice", action="store_true", help="run each program twice in determino, and compare the two runs")
    a.add_argument("--in-determino", help=argparse.SUPPRESS)
    a.add_argument("names", nargs="*", help="only these programs")
    given = a.parse_args()
    if not given.jdk:
        a.error("specify --jdk or set JAVA_HOME")
    if given.in_determino:
        in_determino(given.in_determino, given.jdk)
        return 0
    part, parts = map(int, given.part.split("/"))
    chosen = [p for n, p in enumerate(programs()) if n % parts == part - 1 and (not given.names or p.name in given.names)]
    unknown = set(given.names) - {p.name for p in programs()}
    if unknown or not chosen:
        a.error(f"no program {', '.join(sorted(unknown)) or 'in this part'}")
    # One after the other, for Maven Central's sake.
    for p in chosen:
        try:
            compile_one(p, given.compile_with or given.jdk)
        except (RuntimeError, OSError) as e:
            print(e, flush=True)
    label = pathlib.Path(given.jdk).name
    results = []
    with concurrent.futures.ThreadPoolExecutor(given.jobs) as pool:
        for r in pool.map(lambda p: compare(p, given.jdk, label, given.twice), chosen):
            results.append(r)
            print(f"{r.program:20} {r.real:6.1f} s {r.ours:7.1f} s {r.steps / 1e6:8.1f} M steps  {r.how}", flush=True)
    wrong = [r for r in results if r.how != "same"]
    print(f"{len(results) - len(wrong)} of {len(results)} programs print the same as on {label}")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write(f"{len(results) - len(wrong)} of {len(results)} library programs are the same as on `{label}`\n\n")
            f.writelines(f"- {r.program}: {r.how}\n" for r in wrong)
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main())
