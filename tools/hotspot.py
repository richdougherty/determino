#!/usr/bin/env python3
"""Compile a one-class Java probe, run it so that C2 (or C1) compiles its methods, and print each method's machine
code, decoded by objdump. No disassembler plugin is needed: HotSpot prints the bytes as hex.

  emit.py Probe.java [--n 30000] [--java /path/to/jdk] [--tier c2|c1] [--all] [--run 'qemu-aarch64-static -L root']
          [--arch x86-64|aarch64|ppc64le|riscv64|s390x] [--keep dump.txt] [--also 'pkg.Class::method,...']
          [-- extra JVM options]

The probe's main takes one argument, the number of rounds. Each method to look at is static (or not), small, and is
not inlined (the tool passes dontinline for the class). By default only instructions that touch memory other than
the stack, and calls, jumps and returns, are printed; --all prints every instruction.

--also names library methods to print as well (those the compiler called and didn't inline). In the files that --out
writes, a line "; call ..." after a call says what HotSpot's dump says of it: its kind (static_call, optimized
virtual_call, virtual_call, runtime_call NAME) and the method invoked there.

What it shows: the code of this build on this run. Nothing about how a processor orders it.
"""
import argparse, os, re, subprocess, sys, tempfile

OBJDUMP = {
    "x86-64": ["-mi386:x86-64", "-M", "intel"],
    "aarch64": ["-maarch64"],
    "ppc64le": ["-mpowerpc:common64", "-EL", "-Mpower10"],
    "riscv64": ["-mriscv:rv64"],
    "s390x": ["-ms390:64-bit", "-EB", "-Mzarch"],
}
# Instructions worth a line when not --all, per architecture: a regular expression on the decoded text.
KEEP = {
    "x86-64": r"PTR \[(?!rsp)|^lock|^xchg|^mfence|^sfence|^lfence|^call|^j|^ret|^cmpxchg|^xadd",
    "aarch64": r"^(ldr|str|ldp|stp|ldur|stur|lda|stl|ldx|stx|ldax|stlx|cas|swp|ldadd|ldset|ldclr|ldeor|dmb|isb|bl|b\.|b |cb|tb|ret)",
    "ppc64le": r"^(l[bhwd]|st[bhwd]|sync|lwsync|hwsync|isync|eieio|ptesync|.*arx|.*cx\.|b|bl|blr|bc)",
    "riscv64": r"^(l[bhwd]|s[bhwd] |fence|lr\.|sc\.|amo|j|b|ret|c\.l|c\.s)",
    "s390x": r"^(l|st|cs|laa|bcr|br|j|mvc|n|o|x)",
}
CALL = {"x86-64": r"call\b", "aarch64": r"blr?\b", "ppc64le": r"b[c]?[a-z]*l[a]?\b|bctrl\b", "riscv64": r"jalr?\b", "s390x": r"bras?l?\b|basr\b"}
NOISE = {"x86-64": r"\[r15|rsp-0x", "aarch64": r"x28|sp", "ppc64le": r"\(r1\)|\(r16\)", "riscv64": r"\(sp\)|\(s7\)", "s390x": r"%r15"}


def main():
    argv = sys.argv[1:]
    extra = []
    if "--" in argv:
        i = argv.index("--")
        argv, extra = argv[:i], argv[i + 1:]
    ap = argparse.ArgumentParser()
    ap.add_argument("source")
    ap.add_argument("--n", default="30000")
    ap.add_argument("--java", default=os.environ.get("JAVA_HOME", ""))
    ap.add_argument("--javac", default="javac")
    ap.add_argument("--tier", default="c2", choices=["c2", "c1", "graal"])
    ap.add_argument("--arch", default="x86-64", choices=sorted(OBJDUMP))
    ap.add_argument("--run", default="", help="a prefix for the java command, such as a qemu with its -L root")
    ap.add_argument("--all", action="store_true")
    ap.add_argument("--keep", default="")
    ap.add_argument("--out", default="", help="a directory: every method's whole listing is written there, one file each")
    ap.add_argument("--also", default="", help="library methods to print too, as pkg.Class::method, comma-separated")
    a = ap.parse_args(argv)

    cls = os.path.splitext(os.path.basename(a.source))[0]
    out = tempfile.mkdtemp(prefix="emit-")
    subprocess.run([a.javac, "--release", "21", "-d", out, a.source], check=True, stderr=subprocess.DEVNULL)
    java = os.path.join(a.java, "bin", "java") if a.java else "java"
    tier = {"c2": ["-XX:-TieredCompilation"], "c1": ["-XX:TieredStopAtLevel=1"],
            "graal": ["-XX:+UnlockExperimentalVMOptions", "-XX:+EnableJVMCI", "-XX:+UseJVMCICompiler", "-XX:-TieredCompilation"]}[a.tier]
    cmd = a.run.split() + [java, "-XX:+UnlockDiagnosticVMOptions", "-Xbatch", "-XX:+UseSerialGC", "-XX:+PrintNativeNMethods", *tier,
                           f"-XX:CompileCommand=dontinline,{cls}::*", f"-XX:CompileCommand=print,{cls}::*",
                           *[f"-XX:CompileCommand=print,{m}" for m in a.also.split(",") if m],
                           *extra, "-cp", out, cls, a.n]
    env = dict(os.environ)
    env.pop("_JAVA_OPTIONS", None)
    env.pop("JAVA_TOOL_OPTIONS", None)
    txt = subprocess.run(cmd, capture_output=True, text=True, env=env).stdout
    if a.keep:
        open(a.keep, "w").write(txt)
    print("# " + " ".join(cmd))
    version = ""
    if a.out:
        v = subprocess.run(a.run.split() + [java, "-version"], capture_output=True, text=True, env=env).stderr
        version = " / ".join(l.strip() for l in v.splitlines() if l.strip())
        os.makedirs(a.out, exist_ok=True)
    # "n/a": the compiled wrapper of a native method; kept only if --also names it.
    pat = r"Compiled method \((c1|c2|JVMCI|n/a)\)\s+\d+\s+\d+\s+(?:[!%sbn ]*\d?\s+)?(\S+)::(\S+) .*?\[Verified Entry Point\](.*?)\[(?:Exception Handler|Stub Code|/MachCode)\]"
    seen = 0
    for m in re.finditer(pat, txt, re.S):
        name = m.group(3)
        owner = m.group(2).split(".")[-1].split("$")[-1]
        if name in ("<init>", "<clinit>", "main"):
            continue
        if m.group(1) == "n/a" and f"{m.group(2)}::{name}" not in a.also.split(","):
            continue
        # What the dump says at each address: the relocation's kind and the bytecode invoked there. Without a
        # disassembler HotSpot prints these at the 4-byte unit that holds the address.
        notes, entry, at = {}, None, None
        for line in m.group(4).splitlines():
            c = re.match(r"^\s+0x([0-9a-f]+):\s+;\s*(.*)$", line)
            h = re.match(r"^\s+0x([0-9a-f]+):\s+[0-9a-f]{2,8}", line)
            if c:
                at = int(c.group(1), 16)
                notes.setdefault(at, []).append(c.group(2).strip())
            elif h:
                if entry is None:
                    entry = int(h.group(1), 16)
                at = None
            elif at is not None and line.strip().startswith(";"):
                notes[at].append(line.strip().lstrip(";").strip())
        hx = "".join(re.findall(r"^\s+0x[0-9a-f]+:\s+((?:[0-9a-f]{2,8}[ |]*)+)$", m.group(4), re.M))
        hx = re.sub(r"[^0-9a-f]", "", hx)
        binf = os.path.join(out, "m.bin")
        open(binf, "wb").write(bytes.fromhex(hx))
        dis = subprocess.run(["objdump", "-D", "-b", "binary", *OBJDUMP[a.arch], binf], capture_output=True, text=True).stdout
        print(f"\n{owner}.{name}  ({m.group(1)}, {len(hx) // 2} bytes)")
        seen += 1
        whole = []
        rows = [l.split("\t") for l in dis.splitlines()]
        rows = [r for r in rows if len(r) >= 3]
        offs = [int(r[0].strip().rstrip(":"), 16) for r in rows] + [len(hx) // 2]
        for k, parts in enumerate(rows):
            ins = re.sub(r"\s+", " ", " ".join(parts[2:]).strip())
            whole.append(f"{parts[0].strip():>6} {ins}")
            if re.match(CALL[a.arch], ins) and entry is not None:
                said = [t for u, ts in notes.items() if u + 4 > entry + offs[k] and u < entry + offs[k + 1] for t in ts]
                kinds = r"\{((?:static_call|optimized virtual_call|opt_virtual_call|virtual_call|runtime_call)[^}]*)\}"
                kind = [re.search(kinds, t).group(1) for t in said if re.search(kinds, t)]
                if not kind and k > 0:
                    # A call through a register or a trampoline: its kind stands at the instructions that form the
                    # address, up to eight back and not past another call.
                    j = k
                    while j > 0 and k - j < 8 and not re.match(CALL[a.arch], re.sub(r"\s+", " ", " ".join(rows[j - 1][2:]).strip())):
                        j -= 1
                    back = [t for u, ts in sorted(notes.items()) if u + 4 > entry + offs[j] and u < entry + offs[k] for t in ts]
                    kind = [re.search(kinds, t).group(1) for t in back if re.search(kinds, t)][-1:]
                inv = [re.match(r"\*invoke\w+ (\S+)", t).group(1) for t in said if re.match(r"\*invoke\w+ ", t)]
                whole.append(f"       ; call {kind[0] if kind else 'unknown'}{' ' + inv[0] if inv else ''}")
            if not a.all and (not re.search(KEEP[a.arch], ins) or re.search(NOISE[a.arch], ins)):
                continue
            print(f"  {parts[0].strip():>5} {ins}")
        if a.out:
            with open(os.path.join(a.out, f"{owner}.{name}.s"), "w") as f:
                f.write(f"# {owner}.{name}, {m.group(1)}, {a.arch}, {len(hx) // 2} bytes from the verified entry point\n")
                f.write(f"# {version}\n# options: {' '.join(tier + extra)}\n")
                f.write("\n".join(whole) + "\n")
    if not seen:
        print("no compiled method was printed: raise --n, or look at the dump with --keep", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
