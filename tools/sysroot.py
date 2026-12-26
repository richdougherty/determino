#!/usr/bin/env python3
"""The few libraries of another processor's Linux that a JVM needs under qemu's user mode. sysroot.py aarch64|ppc64le|riscv64|s390x DIRECTORY"""
import gzip, hashlib, os, subprocess, sys, tempfile, urllib.request

arch, to = sys.argv[1:3]
base = "http://ports.ubuntu.com/ubuntu-ports/"
deb = {"aarch64": "arm64", "ppc64le": "ppc64el", "riscv64": "riscv64", "s390x": "s390x"}[arch]
want = ["libc6", "zlib1g", "libgcc-s1", "libstdc++6", "gcc-14-base"]
found = {}
for suite in ("noble", "noble-updates"):
    index = gzip.decompress(urllib.request.urlopen(f"{base}dists/{suite}/main/binary-{deb}/Packages.gz").read()).decode()
    for entry in index.split("\n\n"):
        fields = dict(line.split(": ", 1) for line in entry.split("\n") if ": " in line and not line.startswith(" "))
        if fields.get("Package") in want:
            found[fields["Package"]] = fields
os.makedirs(to, exist_ok=True)
for name in want:
    fields = found[name]
    data = urllib.request.urlopen(base + fields["Filename"]).read()
    if hashlib.sha256(data).hexdigest() != fields["SHA256"]:
        sys.exit(f"{name}: wrong checksum")
    with tempfile.NamedTemporaryFile(suffix=".deb") as f:
        f.write(data)
        f.flush()
        subprocess.run(["dpkg-deb", "-x", f.name, to], check=True)
    print(name, fields["Version"])
for name in ("lib", "lib64"):
    if not os.path.exists(f"{to}/{name}") and os.path.isdir(f"{to}/usr/{name}"):
        os.symlink(f"usr/{name}", f"{to}/{name}")
