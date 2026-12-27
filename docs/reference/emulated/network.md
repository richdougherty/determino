# Network and sockets

The JDK's networking runs unmodified over an emulated kernel, and what is sent stays with the sender until a step lets
it arrive.

## What runs

`Socket`, `ServerSocket`, `DatagramSocket`, `InetAddress`, the `java.nio` channels (sockets, datagrams, pipes, sockets
with a path), `Selector` (epoll), asynchronous channels, virtual threads blocked on sockets, `jdk.httpserver`,
`HttpURLConnection` and `java.net.http.HttpClient`. Test programs `Sockets` and `Web` print what real JDKs 21 and 25
print with `-Djava.net.preferIPv4Stack=true`.

## Machines

- A world can have many machines on one network.
- Machines find each other by name (`m0`, `m1`, or `name=` in `world.java`), and each gets an address (10.0.0.1 and so
  on).
- A machine that lost power answers an old connection with a reset.

## Delivery

Each end of a connection knows only itself. What was sent stays with the sender until a step lets it arrive. This holds
on one machine too: loopback is not instant.

- `world.run()` lets things arrive at once after each thread step. With `hold=["network"]` only steps of the script do.
- A connection request and its answer are arrivals too.

| Step | What it does |
|---|---|
| `arrive M/S/N` | what machine M's socket S has sent gets there: N bytes; 0 is all there is and the end behind it |
| `reset M/S` | the other end's reset comes to it; it can overtake bytes, which then never arrive |
| `deliver N` | delivers datagram number N |
| `lose N`, `twice N` | loses or doubles datagram N, on a lossy network only |
| `cut A/B` | nothing from machine A to B arrives, one way |
| `mend A/B` | heals it |
| `give-up M/S` | the kernel gives up: after 131 s of asking for a connection, or 924.6 s of resending |

- Datagrams can be delivered in any order.
- The network is sure by default. `world.lossy = True` lets packets be lost.
- `world.cut(a, b)` and `world.mend(a, b)` act both ways; the steps act one way.
- A connect that is given up ends with "Connection timed out".
- A datagram to a group (`MulticastSocket`, `DatagramChannel.join`) goes to every machine, as a datagram of its own for
  each: one can get it late or never, and another at once. The sender's machine gets it too, unless
  `IP_MULTICAST_LOOP` is off. All machines are on one network, so the time to live only matters if it is 0.
- `InetAddress.isReachable` asks the other's port 7, as a JDK does that may not ping: an answer that nobody listens there
  is enough.
- `machine.look("net")` shows sockets, pipes, epoll watches, what travels and what is cut.

## Outcomes that can be reached

A test program (`Connections`) is steered to each outcome of: a close with something unread; a write to a closed end
(it goes well until the reset is back); a read that sleeps while another thread closes its socket; a listener closed
with a connection that nobody accepted; one that comes in the middle of its listener's close, and reads a plain end as
if it had been served (the step `shut`, on Linux); a long write ended by a reset. Real JDK 21 showed several of these outcomes.

## Buffers

A sender's kernel keeps 3,781,280 bytes and a receiver 128,000, as measured on Linux 6.18; with writes of another length
4,242,592 bytes in all were seen too.
`setSendBufferSize`, `setReceiveBufferSize` and the options `SO_SNDBUF` and `SO_RCVBUF` change that room, so a small one
brings short writes and full buffers about:

- TCP: each side keeps as many bytes as were asked for. A real Linux kept up to three times as many, by the lengths of
  the pieces.
- Datagrams, and sockets with a path: Linux's own count, which adds to each piece what it costs the kernel. The numbers
  of 1 to 100,000 bytes were the same as on Linux 6.18.
- Asked for too little or too much, a program gets at least 1,152 bytes to receive and 2,304 to send, and at most
  4,194,304, as there.

macOS and Windows have their own sizes and rules: see [macos.md](macos.md) and [windows.md](windows.md).

## Closes that wait, and urgent bytes

- With `SO_LINGER` and a time, `close` puts the end behind the bytes as always, and then waits until the other end's system
  has all of it, or the time is over. On Linux it does so on a non-blocking channel, too. When the time is over nothing is
  lost: bytes and end still arrive. On macOS the JDK's seconds are taken for hundredths of a second, and a
  non-blocking channel doesn't wait. On Windows the connection is reset when the time is over. There a non-blocking channel
  can't be closed so: `close` throws, and the other end hears of no end.
- A channel that is registered with a selector never waits: the JDK switches the linger time off first.
- `Socket.sendUrgentData` sends a byte that the other end sees only with `setOOBInline(true)`. On Linux and macOS no read goes
  across the last urgent byte, so one shows by where reads end. On Windows it doesn't show. A Linux makes an earlier urgent
  byte an ordinary one again when the next comes.

## IPv6

A machine has IPv6 if it is made with `ipv6=True` in `world.java(...)` (Java `.ipv6(true)`, the debugger `--ipv6`, the Rust
program `ipv6`). Most real machines have it. Without it the JDK finds a kernel that has none.

- Its loopback interface then has `::1` as well. `localhost` is both addresses, and
  `java.net.preferIPv6Addresses` says which comes first.
- As on real systems, most sockets of a JVM then speak both: a server that names no address hears clients of `127.0.0.1` and
  `::1`, and its own address is `/0:0:0:0:0:0:0:0`.
- What can't be reached, bound or mixed fails with each system's own exception and words. The test program `BothKinds`
  asks for some hundred such cases. What it prints on emulated Linux, macOS and Windows are the lines that real JVMs printed
  on Ubuntu 24.04, macOS 15 and 26, and Windows Server 2025 and 11.
- Machines reach each other by IPv4 only. There are no link-local addresses and no scopes, and a group of IPv6 stops the run by
  name.
- With `-Djava.net.preferIPv4Stack=true` a JVM doesn't use it, as everywhere.

## Not modelled, or simpler

- IPv6 between machines, and its groups: see [above](#ipv6).
- Edge-triggered epoll stops the run by name. The JDK never asks for it.
- An urgent byte for which a non-blocking socket has no room: macOS has other words for that.

In the code: `src/net/sockets.rs`, `src/os/calls.rs`, `src/net/mod.rs`, `src/jvm/native/net.rs`.
