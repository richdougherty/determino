#!/usr/bin/env python3
"""Runs a real server in a world, through the debugger, and does something to it on the way.

  python3 clusters/run.py kafka
  python3 clusters/run.py zookeeper [power | cut | all]

power: the leader's machine fails and starts again; cut: nothing gets to the leader's machine or from it, for a while;
all: the machines of all three servers fail at once. JDK=DIRECTORY says which JDK, else it is JAVA_HOME's.
"""
import os
import pathlib
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent


class World:
    """The debugger, a command at a time. What the consoles say is printed on the way."""

    def __init__(self, words):
        run = ["cargo", "run", "-q", "--manifest-path", str(HERE.parent.parent / "Cargo.toml"), "--"]
        self.p = subprocess.Popen(run + words, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        self.answer()

    def answer(self):
        out = ""
        while not out.endswith("> "):
            c = self.p.stdout.read(1)
            if not c:
                sys.exit("it ended: " + out)
            out += c
        return out[:-2]

    def do(self, command):
        self.p.stdin.write(command + "\n")
        self.p.stdin.flush()
        out = self.answer()
        for line in out.splitlines():
            if line.startswith("console"):
                print(line, flush=True)
            if line.startswith("error"):
                sys.exit(line)
        return out

    def until(self, text, at_most=1000):
        for _ in range(at_most):
            if text in self.do("cooperative 2000000"):
                return
        sys.exit(f"no \"{text}\" in {2 * at_most} million steps")

    def leader(self):
        """Who listens where the followers of a ZooKeeper come to."""
        return next(m for m in range(3) if ":2888 to nobody" in self.do(f"look net {m}"))


def made(name, main):
    """The program with its libraries, as a word for the debugger."""
    at = HERE / name
    if not (at / "lib").exists():
        subprocess.run(["mvn", "-q", "dependency:copy-dependencies", f"-DoutputDirectory={at}/lib"], cwd=at, check=True)
    subprocess.run(["javac", "-proc:none", "-cp", f"{at}/lib/*", "-d", str(at / "classes"), str(at / f"{main}.java")], check=True)
    jars = sorted(f"lib/{j.name}" for j in (at / "lib").glob("*.jar"))
    return f"java:{at}:{','.join(jars + ['classes'])}:{main}"


def main():
    what, does = (sys.argv + ["", ""])[1:3]
    jdk = [f"jdk:{os.environ['JDK']}"] if "JDK" in os.environ else []
    if what == "kafka":
        World(["plain", "seed:7", *jdk, made("kafka", "Broker")]).until("over")
        return
    if what != "zookeeper":
        sys.exit(__doc__)
    w = World(["plain", "ext4", "seed:7", *jdk, "give:3", *[made("zookeeper", "ZooKeepers")] * 4])
    w.until("wrote 4")
    first = w.leader()
    links = [f"{a}/{b}" for m in range(4) if m != first for a, b in ((first, m), (m, first))]
    print("the leader is", first, flush=True)
    if does == "power":
        w.do(f"power {first}")
    elif does == "all":
        for m in range(3):
            w.do(f"power {m}")
    elif does == "cut":
        for link in links:
            w.do(f"cut {link}")
    w.until("wrote 9")
    print("the leader is", w.leader(), flush=True)
    if does == "cut":
        for link in links:
            w.do(f"mend {link}")
    w.until("over")


main()
