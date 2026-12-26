#!/bin/bash
# What Linux itself does with files, pipes and TCP: every program of this folder, into out/. Needs gcc, python3 and root (power.py and far.c).
set -u
cd "$(dirname "$0")"; mkdir -p out; T=$(mktemp -d)
{ uname -a; lscpu; free -m; df -T . /dev/shm; } > out/machine.txt
run() { # name, seconds, command...
  local name=$1 limit=$2; shift 2
  timeout "$limit" "$@" > "out/$name.txt" 2>&1; echo "$name: exit $?" | tee -a out/summary.txt
}
: > out/summary.txt
for c in net far arrive epoll running dsync; do gcc -O2 -pthread -w $c.c -o "$T/$c" || echo "$c: not compiled" | tee -a out/summary.txt; done
run net 120 "$T/net"
run arrive 120 "$T/arrive" 10
run epoll 120 "$T/epoll"
run turns 600 python3 turns.py 3000
mkdir "$T/disk" /dev/shm/running
run running-disk 300 "$T/running" "$T/disk" 5 1 2 3 4 5 6 7 8
run running-memory 300 "$T/running" /dev/shm/running 5 1 2 3 4 5 6 7 8
info=$(ls /proc/fs/jbd2/*/info 2>/dev/null | head -1)
[ -n "$info" ] && (cd "$T/disk" && timeout 300 sudo "$T/dsync" "$info") > out/dsync.txt 2>&1
run far 300 sudo "$T/far"
run power-quick-disk 900 sudo python3 power.py "$T/quick" 0 6 300
run power-slow-disk 900 sudo python3 power.py "$T/slow" 0.05 6 300
