# Network and sockets

The JDK's networking runs unmodified over an emulated kernel. Sent data stays with the sender until a step lets it arrive.

## Supported networking APIs

`Socket`, `ServerSocket`, `DatagramSocket`, `InetAddress`, `java.nio` channels (sockets, datagrams, pipes, and sockets with a path), `Selector` (epoll), asynchronous channels, virtual threads blocked on sockets, `jdk.httpserver`, `HttpURLConnection`, and `java.net.http.HttpClient` all run. The test programs `Sockets` and `Web` match the output of real JDKs 21 and 25 with `-Djava.net.preferIPv4Stack=true`.

## Machines

- A world can have multiple machines on one network.
- Machines find each other by name (`m0`, `m1`, or `name=` in `world.java`), and each gets an address (10.0.0.1 and so on).
- A machine that lost power answers an old connection with a reset.
- An idle connection does not detect that the peer lost power or became unreachable unless `SO_KEEPALIVE` is set. With `SO_KEEPALIVE`, the connection ends with a reset or timeout after the system default intervals (two hours or more) or the socket's configured options (`ExtendedSocketOptions.TCP_KEEPIDLE` and related options).

## Names

`world.set_addresses(name, addresses)` (Java `world.setAddresses(name, ...)`) sets what a host name resolves to on every machine from then on. Give addresses, or machines in Python. A lookup returns them in the given order, and an empty list makes the name unknown:

```python
import determino

world = determino.World()

# No machine has the first address: connecting to it times out.
world.set_addresses("db", ["10.0.0.99", "10.0.0.2"])

# Later, the name server gives another answer.
world.set_addresses("db", ["10.0.0.2"])
```

A machine always finds itself under its own name. Java keeps an answer for 30 seconds of the machine's time and a failed lookup for 10, so a program can use an old address after the change, as on a real machine.

## Delivery

Each end of a connection knows only itself. Sent data stays with the sender until a step lets it arrive. This applies on one machine too: loopback is not instant.

- `world.run()` lets pending arrivals happen immediately after each thread step, and delivers a datagram once nothing else can happen. A thread that polls without waiting (`receive` on a non-blocking channel, `selectNow`) can always go on, so each poll of datagram sockets that finds nothing delivers one datagram after the thread's turn: the oldest that is due for these sockets, or else the oldest that is due anywhere, such as the request whose reply the thread polls for. Polling does not advance the clock. With `hold=["network"]`, only script steps do either: `step("arrive ...")` for a connection's data and `step("deliver ...")` for a datagram.
- A connection request and its answer are arrivals too.

| Step | What it does |
|---|---|
| `arrive M/S/N` | delivers N bytes sent by machine M's socket S; 0 delivers all remaining bytes and the end behind them. For a connection request, N is the listener, counted from 0, if several use the port with `SO_REUSEPORT` |
| `reset M/S` | delivers the other end's reset to M/S; it can overtake bytes, which then never arrive |
| `deliver N` | delivers datagram number N |
| `damage N` | datagram N arrives with a wrong checksum, at a machine with Linux |
| `lose N`, `twice N` | loses or duplicates datagram N, on a lossy network only |
| `cut A/B` | blocks arrivals from machine A to B, one way |
| `mend A/B` | heals the cut from A to B |
| `latency A/B/N` | what machine A sends to B from now on takes N nanoseconds |
| `bandwidth A/B/N` | the link from machine A to B carries N bytes per second from now on; 0 removes the limit |
| `give-up M/S` | makes the kernel give up: after 131 s of asking for a connection, or 924.6 s of resending |

- Datagrams can be delivered in any order.
- The network is reliable by default. Setting `world.lossy = True` allows packets to be lost.
- `world.disconnect(a, b)` and `world.reconnect(a, b)` act in both directions; the steps act one way.
- `world.partition([a, b], [c])` cuts every link between machines of different groups, in both directions. A machine in no group is alone. `world.heal()` mends every cut link.
- `world.set_latency(a, b, seconds)` sets the latency in both directions. A sent message can arrive only after that time has elapsed on the sender's monotonic clock, and may still arrive later. Bytes on a connection stay in order; datagrams can overtake each other. A `connect` call takes one round trip. With zero latency, messages can arrive immediately.
- `world.set_bandwidth(a, b, bytes_per_second)` limits the link in each direction; `None` removes the limit. Data waits until the link has sent what was written before it, by any connection, and then takes the link's latency. Headers do not count. A link has no limit by default.
- A name lookup takes no time by default. `thread.delay(seconds)` makes the lookup that a thread is about to do take longer.
- A connect call that is given up ends with "Connection timed out".
- A datagram sent to a group (`MulticastSocket`, `DatagramChannel.join`) goes to every machine as a separate datagram for each: one machine can get it late or never, and another immediately. The sender's machine gets it too, unless `IP_MULTICAST_LOOP` is off. All machines are on one network, so the time to live matters only if it is 0.
- IPv6 multicast groups (`ff02::1:5`) work on Linux, and stop the run on macOS and Windows. As on real Linux, sending to one over the loopback interface fails with `Network is unreachable`.
- `InetAddress.isReachable` queries the other machine's port 7, as a JDK does when it cannot ping: an answer that nobody listens there is enough.
- `machine.look("net")` shows sockets, pipes, epoll watches, what is in flight, and what is cut.
- `machine.look("links")` shows each link between two machines as open or cut, with its latency, and each datagram in flight with whether a cut link holds it.

### Ports in TIME_WAIT

After a TCP connection closes, the port of the side that initiated the close stays in `TIME_WAIT`. The `RestingPort` test program matches the output of real machines:

| | Linux | macOS | Windows |
|---|---|---|---|
| Duration | 60 seconds | 30 seconds | 120 seconds |
| Binding another socket to the port | Only if both the old and new sockets set `SO_REUSEADDR` | Only if the new socket sets `SO_REUSEADDR` | Always |
| Reconnecting to the same address | Immediately | Fails with `Address already in use` until `TIME_WAIT` expires | Fails with `Address already in use: connect` until `TIME_WAIT` expires |

On Linux and macOS, `ServerSocket` and the sockets it accepts have `SO_REUSEADDR` enabled by default, so a server can restart on the same port immediately.

### Damaged datagrams

Linux does not check a datagram longer than 68 bytes until somebody reads it or, on a blocking socket, asks for it. With a non-blocking channel, a selector therefore reports a damaged datagram as readable, and `receive` then returns null. An event loop that expects a datagram after each such report fails there. Shorter damaged datagrams are dropped on arrival. Real Linux 6.18 with JDK 21 shows both. Only the step `damage N` causes this, because damage is rare on real networks.

## Outcomes that can be reached

The test program `Connections` is steered to each of these outcomes:

- a close with unread data
- a write to a closed end (it succeeds until the reset returns)
- a read that sleeps while another thread closes its socket
- a listener closed with an unaccepted connection pending
- a connection that arrives in the middle of its listener's close and reads a plain end as if it had been served (the step `shut`, on Linux)
- a long write ended by a reset

Real JDK 21 showed several of these outcomes.

## Buffers

A sender's kernel keeps 3,781,280 bytes and a receiver's keeps 128,000, as measured on Linux 6.18. With writes of another length, 4,242,592 bytes in total were also seen.

`setSendBufferSize`, `setReceiveBufferSize`, and the options `SO_SNDBUF` and `SO_RCVBUF` change those sizes. A small size causes short writes and full buffers:

- TCP: each side keeps the exact number of bytes requested. Real Linux kept up to three times as many, depending on the lengths of the pieces.
- Datagrams, and sockets with a path: the kernel uses Linux's own count, which adds per-piece kernel overhead. Counts for 1 to 100,000 bytes matched Linux 6.18.
- When a program asks for too little or too much, it gets at least 1,152 bytes to receive and 2,304 to send, and at most 4,194,304, as on Linux 6.18.

macOS and Windows have their own sizes and rules: see [macos.md](macos.md) and [windows.md](windows.md).

## Closes that wait, and urgent bytes

- With `SO_LINGER` and a timeout, `close` puts the end behind the bytes as usual, then waits until the other end's system has all of it or the timeout expires. On Linux, it waits on a non-blocking channel too. When the timeout expires, nothing is lost: the bytes and the end still arrive. On macOS, the JDK's seconds are treated as hundredths of a second, and a non-blocking channel does not wait. On Windows, the connection is reset when the timeout expires. Also on Windows, a non-blocking channel cannot be closed this way: `close` throws, and the other end receives no end.
- A channel registered with a selector never waits: the JDK turns off the linger timeout first.
- `Socket.sendUrgentData` sends a byte that the other end sees only with `setOOBInline(true)`. On Linux and macOS, no read crosses the last urgent byte, so an urgent byte shows by where reads end. On Windows, it does not show. On Linux, an earlier urgent byte becomes an ordinary byte again when the next urgent byte arrives.

## IPv6

A machine has IPv6 if it is created with `ipv6=True` in `world.java(...)` (Java `.ipv6(true)`, the debugger `--ipv6`, or the Rust program `ipv6`). Most real machines have IPv6. Without it, the JDK sees a kernel that has none.

- The loopback interface then has `::1` as well. `localhost` resolves to both addresses, and `java.net.preferIPv6Addresses` determines which comes first.
- As on real systems, most sockets of a JVM then handle both: a server that names no address accepts clients from `127.0.0.1` and `::1`, and its own address is `/0:0:0:0:0:0:0:0`.
- Operations that cannot reach, bind, or mix addresses fail with each system's own exception and message. The test program `BothKinds` tests about a hundred such cases. Its output on emulated Linux, macOS, and Windows matches the lines that real JVMs printed on Ubuntu 24.04, macOS 15 and 26, and Windows Server 2025 and 11.
- Machines that both have IPv6 reach each other by it as well. Next to `10.0.0.1`, a machine has `fd00::1` (`machine.ipv6_address`, Java `ipv6Address()`), and its name resolves to both. As on real systems, Java returns the IPv4 address first unless `java.net.preferIPv6Addresses` says otherwise.
- The test program `NearSix` checks streams, datagrams, names, and interfaces between two such machines. Its output matches what JDK 21 and 25 printed on Ubuntu 24.04. macOS and Windows were not compared.
- There are no link-local addresses, and an IPv6 group stops the run by name.
- With `-Djava.net.preferIPv4Stack=true`, a JVM does not use IPv6, as elsewhere.

## Not modelled, or simpler

- IPv6 groups and link-local addresses: see [above](#ipv6). [Scripted processes](../../guides/started-programs.md) connect by IPv4.
- Edge-triggered epoll stops the run by name. The JDK never asks for it.
- An urgent byte for which a non-blocking socket has no room: macOS has other words for that.

In the code: `crates/guest/src/net/sockets/mod.rs`, `src/os/net_calls.rs`, `crates/guest/src/net/mod.rs`, `crates/jvm/src/jvm/native/net.rs`.
