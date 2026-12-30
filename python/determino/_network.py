"""What each socket holds, and what became of all data that was sent: `World.sockets` and `World.network_summary`."""
from __future__ import annotations

import ipaddress
from collections import Counter
from typing import TYPE_CHECKING, NamedTuple, Optional

if TYPE_CHECKING:
    from ._thread import Thread
    from ._world import World


class SocketState:
    """One socket: one end of a connection, a listener, or a socket for datagrams.

    machine: the number of its machine.
    number: its number there, as the steps `arrive` and `reset` use it.
    process: the number of the process that has it open, or `None` if it was closed and still has data to deliver.
    kind: "tcp" or "udp".
    state: "new", "listening", "connecting", "connected", or "reset".
    local: its address and port.
    remote: the address and port of the other end, or `None`.
    recv_buffered: bytes in the receive buffer, which the program has not read.
    recv_datagrams: how many datagrams these bytes are.
    recv_buffer_free: free space in the receive buffer, in bytes.
    send_pending: bytes that the program has written and that have not arrived at the other end: in the send buffer or in flight.
    fin_received: whether the other end has shut down its output and all its data has arrived.
    output_shut_down: whether this end has shut down its output.
    blocked_readers: threads blocked in a read.
    blocked_writers: threads blocked in a write.
    peer: the machine and number of the socket at the other end, or `None`.
    accept_queue: for a listener, how many connections wait to be accepted.
    backlog: for a listener, the limit of that queue.
    selected_for_read: whether a selector is registered for reads.
    selected_for_write: whether a selector is registered for writes.
    has_reader: whether a thread is blocked in a read or a selector is registered for reads. Selectors do not count on Windows."""

    def __init__(self, world: World, of, kind, state, local, remote, bytes, over, blocked, watched, more):
        from ._thread import Thread
        self.machine, self.number, self.process = of
        self.kind, self.state, self.local, self.remote = kind, "reset" if state == "over" else state, local, remote
        self.recv_buffered, self.recv_datagrams, self.send_pending, self.recv_buffer_free = bytes
        self.fin_received, self.output_shut_down = over
        self.blocked_readers: list[Thread] = [Thread(world, who) for who in blocked[0]]
        self.blocked_writers: list[Thread] = [Thread(world, who) for who in blocked[1]]
        self.selected_for_read, self.selected_for_write = watched
        self.has_reader: bool = bool(self.blocked_readers) or self.selected_for_read
        self.peer: Optional[tuple[int, int]] = more[0]
        self.accept_queue, self.backlog = more[1:]
        self._scripted = self.process is not None and world._native.is_scripted((self.machine, self.process))

    def __str__(self) -> str:
        if self.kind == "tcp" and self.state == "listening":
            return f"{self.local} listening" + (f"; accept queue {self.accept_queue} of {self.backlog}" if self.accept_queue else "")
        said = []
        if self.recv_buffered or self.recv_datagrams:
            much = f"{self.recv_datagrams} datagrams ({self.recv_buffered} bytes)" if self.kind == "udp" else f"{self.recv_buffered} bytes"
            said.append(f"{much} in receive buffer" + ("" if self.has_reader or self._scripted else ", no reader or selector"))
        if self.send_pending:
            said.append(f"{self.send_pending} bytes in send buffer or in flight")
        if self.kind == "tcp" and not self.recv_buffer_free:
            said.append("receive buffer full")
        said += [f"{t.name or t._step_id} blocked in read" for t in self.blocked_readers]
        said += [f"{t.name or t._step_id} blocked in write" for t in self.blocked_writers]
        selected = [what for what, on in (("read", self.selected_for_read), ("write", self.selected_for_write)) if on]
        if selected:
            said.append(f"selector registered for {' and '.join(selected)}")
        if self.fin_received:
            said.append("FIN received")
        if self.output_shut_down:
            said.append("output shut down")
        if self.process is None:
            said.append("closed")
        if self.state == "reset":
            said.append("reset")
        to = f" -> {self.remote}" if self.remote else ""
        return f"{self.local}{to}: {'; '.join(said) or 'buffers empty, no reader or writer'}"

    def __repr__(self) -> str:
        return f"<{self.kind} {self}>"


class Sockets(list):
    """The sockets of a world, a list of `SocketState`. `print` shows one line for each, the two ends of a connection together."""

    def __str__(self) -> str:
        left, lines = list(self), []
        while left:
            s = left.pop(0)
            lines.append(str(s))
            other = next((o for o in left if s.remote and s.kind == o.kind == "tcp" and (o.local, o.remote) == (s.remote, s.local)), None)
            if other:
                left.remove(other)
                lines.append(str(other))
        return "\n".join(lines) or "no sockets"


class InFlight(NamedTuple):
    """Data that one socket has sent and that has not arrived: one entry of `World.in_flight`.

    sender: the address and port that sent it.
    receiver: the address and port that it was sent to.
    protocol: "tcp", "udp", or "icmp".
    flags: for TCP "SYN", "ACK", "FIN", and "RST"; for ICMP "port unreachable".
    data: the bytes, for TCP all that this end has sent and the other end has not received.
    arrives: the earliest time it can arrive, on the monotonic clock of the sender's machine in seconds, or `None` if the link has no
        latency and no bandwidth limit.
    machine: the number of the sender's machine.
    socket: the number of the sender's TCP socket there, as in `SocketState.number`."""

    sender: str
    receiver: str
    protocol: str
    flags: list[str]
    data: bytes
    arrives: Optional[float]
    machine: int
    socket: Optional[int]

    def __str__(self) -> str:
        said = [*self.flags] + ([f"{len(self.data)} bytes"] if self.data or self.protocol == "udp" else [])
        when = "" if self.arrives is None else f", arrives at {self.arrives:.6f} s"
        return f"{self.protocol} {self.sender} -> {self.receiver}: {', '.join(said)}{when}"


class Flow(NamedTuple):
    """What became of the bytes in one direction of a connection.

    sender: the address and port of the end that wrote them.
    receiver: the address and port of the end that reads them.
    written: how many bytes the sender's program wrote; the system accepted them.
    read: how many of them the receiver's program read.
    unread: how many are in the receive buffer.
    in_flight: how many have not arrived: in the sender's send buffer or on the network.
    dropped: how many were discarded because an end was closed or reset before they were read."""

    sender: str
    receiver: str
    written: int
    read: int
    unread: int
    in_flight: int
    dropped: int

    def __str__(self) -> str:
        parts = [f"{n} {what}" for n, what in ((self.unread, "in receive buffer"), (self.in_flight, "in flight"), (self.dropped, "DROPPED")) if n]
        rest = f", {', '.join(parts)}" if parts else ""
        return f"{self.sender} -> {self.receiver}: {self.written} bytes written, {self.read} read{rest}"


class Datagram(NamedTuple):
    """One distinct datagram, and how often each thing happened to it. Datagrams with the same ports and data count as one.

    sender, receiver: the ports, as "5000".
    data: the bytes.
    sent: how often the system accepted it.
    failed: how often sending it failed, for example with `EAGAIN` because the send buffer was full.
    received: how often a program received it.
    pending: how many copies are in flight or in the receive buffer."""

    sender: str
    receiver: str
    data: bytes
    sent: int
    failed: int
    received: int
    pending: int

    def __str__(self) -> str:
        data = repr(self.data if len(self.data) <= 40 else self.data[:40]) + ("" if len(self.data) <= 40 else f"... ({len(self.data)} bytes)")
        return (f"{self.sender} -> {self.receiver} {data}: sent {self.sent}, failed {self.failed}, received {self.received}, "
                f"pending {self.pending}")


class NetworkSummary:
    """What became of all data that was sent while the world was observed: the result of `World.network_summary`.

    flows: a `Flow` for each direction of each connection that carried bytes.
    datagrams: a `Datagram` for each distinct one.
    never_sent: datagrams that failed to send and that the program did not send again.
    resent: datagrams that were sent more than once. Protocols that resend dropped packets do this on purpose.
    undelivered: datagrams that were sent, that no program received, and that are not pending.
    dropped: flows with dropped bytes.
    clean: whether `dropped`, `never_sent`, `resent`, and `undelivered` are all empty.

    `print` shows the flows, the totals of the datagrams, and each datagram in one of the lists. The summary covers sockets only:
    data that a program kept in its own queue and never wrote is not included. Compare `written` with what the program should
    have written to find that."""

    def __init__(self, flows: list[Flow], datagrams: list[Datagram], groups: set):
        self.flows, self.datagrams = flows, datagrams
        self.dropped = [f for f in flows if f.dropped]
        self.never_sent = [d for d in datagrams if d.failed and not d.sent]
        self.resent = [d for d in datagrams if d.sent > 1]
        # One to a group can be received once by each member, or have none.
        self.undelivered = [d for d in datagrams if d.sent > d.received + d.pending and d not in groups]

    @property
    def clean(self) -> bool:
        return not (self.dropped or self.never_sent or self.resent or self.undelivered)

    def __str__(self) -> str:
        lines = [str(f) for f in self.flows]
        if self.datagrams:
            total = [sum(getattr(d, name) for d in self.datagrams) for name in ("sent", "received", "pending", "failed")]
            lines.append("datagrams: {} sent, {} received, {} pending, {} failed".format(*total))
        for title, all in (("failed and never sent", self.never_sent), ("resent", self.resent),
                           ("undelivered", self.undelivered)):
            if all:
                lines.append(f"{title}: {len(all)}")
                lines += [f"  {d}" for d in all[:MOST]] + ([f"  and {len(all) - MOST} more"] if len(all) > MOST else [])
        return "\n".join(lines) or "no data sent"

    def __repr__(self) -> str:
        return f"<network summary: {len(self.flows)} flows, {len(self.datagrams)} datagrams{'' if self.clean else ', not clean'}>"


#: So many datagrams of each list are printed.
MOST = 10


def port(address: Optional[str]) -> str:
    return (address or "").rpartition(":")[2]


def is_group(address: str) -> bool:
    try:
        return ipaddress.ip_address(address.rpartition(":")[0].strip("[]")).is_multicast
    except ValueError:
        return False


def summary(world: World) -> NetworkSummary:
    written: Counter = Counter()
    read: Counter = Counter()
    sent, failed, received, pending = Counter(), Counter(), Counter(), Counter()
    to_groups = set()
    for _, _, _, is_sent, local, remote, data, is_datagram, error in world._native.all_traffic():
        if not is_datagram:
            if error is None:
                (written if is_sent else read)[(local, remote) if is_sent else (remote, local)] += len(data)
            continue
        key = (port(local), port(remote), data) if is_sent else (port(remote), port(local), data)
        (failed if error else sent if is_sent else received)[key] += 1
        if is_sent and is_group(remote):
            to_groups.add(key)
    for sender, receiver, data, _ in world._native.undelivered():
        pending[(port(sender), port(receiver), data)] += 1
    unread, in_flight = Counter(), Counter()
    for s in world.sockets():
        if s.kind == "tcp" and s.remote:
            unread[(s.remote, s.local)] += s.recv_buffered
            in_flight[(s.local, s.remote)] += s.send_pending
    flows = []
    for key in dict.fromkeys([*written, *read]):
        counts = (written[key], read[key], unread[key], in_flight[key])
        flows.append(Flow(*key, *counts, max(0, counts[0] - sum(counts[1:]))))
    datagrams = [Datagram(*key, sent[key], failed[key], received[key], pending[key])
                 for key in dict.fromkeys([*sent, *failed, *received])]
    groups = {d for d in datagrams if (d.sender, d.receiver, d.data) in to_groups}
    return NetworkSummary(flows, datagrams, groups)
