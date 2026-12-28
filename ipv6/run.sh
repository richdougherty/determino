#!/bin/sh
# Two network namespaces as two machines, m0 and m1, each with an address of IPv4 and one of IPv6; NearSix between them.
set -e
cd "$(dirname "$0")"
java=$(readlink -f "$(command -v java)")
mkdir -p out classes
javac -d classes NearSix.java
for n in 0 1; do
    sudo ip netns add m$n
    sudo mkdir -p /etc/netns/m$n
    printf '127.0.0.1 localhost\n::1 localhost\nfd00::1 m0\n10.0.0.1 m0\nfd00::2 m1\n10.0.0.2 m1\n' | sudo tee /etc/netns/m$n/hosts > /dev/null
done
sudo ip link add v0 type veth peer name v1
for n in 0 1; do
    sudo ip link set v$n netns m$n
    sudo ip -n m$n link set v$n name eth0
    sudo ip -n m$n link set lo up
    sudo ip -n m$n addr add 10.0.0.$((n + 1))/24 brd + dev eth0
    sudo ip -n m$n addr add fd00::$((n + 1))/64 dev eth0 nodad
    sudo ip -n m$n link set eth0 up
done
sleep 3
on() {
    n=$1; shift
    sudo ip netns exec m$n unshare -u sh -c "hostname m$n; timeout 90 $java -cp classes $*"
}
on 0 NearSix serves > out/serves.txt 2>&1 &
sleep 3
on 1 NearSix m0 > out/asks.txt 2>&1 || true
wait || true
cat out/serves.txt out/asks.txt
