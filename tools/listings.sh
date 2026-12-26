#!/bin/bash
# listings.sh hotspot|openj9 JDK x86-64|aarch64|ppc64le|riscv64|s390x OUT ['qemu-ppc64le-static -cpu power9 -L SYSROOT']
# The machine code that the JVM's compilers make of every method in code/, one file each, into OUT/PROBE/COMPILER.
# Needs a javac 21 or later, python3 and binutils-multiarch. With the last argument the JDK is another processor's, run by qemu.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
jvm=$1 jdk=$2 arch=$3 out=$4 run=${5:-}
: "${JAVAC:=javac}"
failed=0
for source in "$here"/../code/*.java; do
  name=$(basename "$source" .java)
  if [ "$jvm" = hotspot ]; then
    for tier in c2 c1; do
      python3 "$here/hotspot.py" "$source" --java "$jdk" --javac "$JAVAC" --n 20000 --tier $tier --arch "$arch" --run "$run" \
        --out "$out/$name/$tier" > /dev/null || { echo "nothing printed: $name $tier"; failed=1; }
    done
  else
    for level in "" scorching; do
      python3 "$here/openj9.py" "$source" --java "$jdk" --n 20000 --opt "$level" --run "$run" --out "$out/$name/${level:-default}" ||
        { echo "nothing printed: $name $level"; failed=1; }
    done
  fi
done
exit $failed
