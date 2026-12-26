#!/usr/bin/env python3
"""The machine code OpenJ9's JIT makes of each method of a probe, from its own trace (no disassembler needed).

  openj9.py Probe.java --java /path/to/semeru [--n 30000] [--opt warm|hot|scorching|...] [--run 'qemu-... -L root'] --out dir

Runs the probe's main with one argument (the rounds) under
  -Xjit:count=N,disableAsyncCompilation,{Probe.*}(traceCG,log=...)   (with optLevel=... if --opt is given)
and writes, for each method of the probe that was compiled, the instructions after binary encoding, from the
method's entry on: mnemonic, operands and the trace's own remark. Addresses and bytes are left out so that two runs
compare. If a method was compiled more than once the last listing wins, and the file says at which level.
"""
import argparse, glob, os, re, subprocess, sys, tempfile

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("source"); ap.add_argument("--java", required=True); ap.add_argument("--n", default="30000")
    ap.add_argument("--opt", default=""); ap.add_argument("--run", default=""); ap.add_argument("--out", required=True)
    ap.add_argument("--count", default="1000")
    a = ap.parse_args()
    name = os.path.basename(a.source)[:-5]
    env = {k: v for k, v in os.environ.items() if k not in ("_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS")}
    with tempfile.TemporaryDirectory() as d:
        javac = os.path.join(a.java, "bin", "javac")
        if a.run:  # compile with any javac that runs here; the class files don't depend on the machine
            javac = os.environ.get("JAVAC", "javac")
        subprocess.run([javac, "--release", "21", "-d", d, a.source], check=True, env=env, capture_output=True)
        log = os.path.join(d, "jit.log")
        opt = f",optLevel={a.opt}" if a.opt else ""
        xjit = f"-Xjit:count={a.count},disableAsyncCompilation{opt},{{{name}.*}}(traceCG,log={log})"
        cmd = a.run.split() + [os.path.join(a.java, "bin", "java"), "-Xshareclasses:none", xjit, "-cp", d, name, a.n]
        try:
            r = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=600)
        except subprocess.TimeoutExpired:
            sys.exit(f"{name}: no end after 10 minutes")
        version = subprocess.run(a.run.split() + [os.path.join(a.java, "bin", "java"), "-version"], env=env, capture_output=True, text=True).stderr
        vm = next((l.strip() for l in version.splitlines() if "OpenJ9" in l), version.strip().splitlines()[-1] if version.strip() else "?")
        text = "".join(open(f, errors="replace").read() for f in sorted(glob.glob(log + "*")))
    os.makedirs(a.out, exist_ok=True)
    blocks = re.findall(r'title="Post Binary Instructions"\s+method="([^"]+)"\s+hotness="([^"]+)">(.*?)</instructions>', text, re.S)
    seen = 0
    for method, hot, body in blocks:
        short = method.split("(")[0].split(".")[-1].strip("<>")  # init for <init>: GitHub refuses the brackets in a file name
        lines, started = [], False
        for line in body.splitlines():
            m = re.match(r"\s*0x[0-9a-f]+\s+[0-9a-f]+\s+\[[^\]]*\]\s?(.*)", line)
            if not m:
                continue
            rest = m.group(1)
            # Drop the code bytes: pairs of hex digits (or 8-digit words on RISC machines) before the mnemonic.
            rest = re.sub(r"^(?:[0-9a-f]{2} )+\s*", "", rest)
            rest = re.sub(r"^\s*(?:[0-9a-f]{8}\s+)?(?:[0-9a-f]{4}\s+)?\d+\s*\t", "", rest)  # AArch64, POWER, z: the word, then a flag
            rest = re.sub(r"^[0-9a-f]{8}\s+", "", rest).strip()
            if not started:
                started = rest.startswith("proc") or "\tproc" in rest or rest.split("#")[0].strip() == "proc"
                continue
            rest = re.sub(r"0x0000[0-9a-f]{12}|\b0000[0-9A-F]{12}\b|0x[0-9a-f]{9,}", "ADDR", rest)
            rest = re.sub(r"\[\s?[0-9A-Fa-fx]{8,}\s?\]", "[N]", rest)
            rest = re.sub(r"\s+", " ", rest)
            if re.match(r"(assocreg|vfpSave|vfpRestore|fence Relative .*BBEnd)", rest):
                continue  # the trace's own bookkeeping, no instruction
            if re.match(r"fence \(BBEnd", rest):
                continue
            b = re.match(r"fence Relative .*BBStart <(block_\d+)>(.*)", rest) or re.match(r"fence \(BBStart \((block_\d+)\)\)(.*)", rest)
            if b:
                rest = f"; {b.group(1)}{b.group(2)}"
            if rest:
                lines.append(rest)
        if not lines:
            continue
        seen += 1
        with open(os.path.join(a.out, short + ".txt"), "w") as f:
            f.write(f"# {vm}\n# {method} at {hot}; options: -Xjit:count={a.count},disableAsyncCompilation{opt}\n")
            f.write("\n".join(lines) + "\n")
    print(f"{name}: {seen} listings of {len(blocks)} compilations", file=sys.stderr)
    if not blocks:
        sys.stderr.write(r.stdout[-500:] + r.stderr[-1500:])
        sys.exit(1)

main()
