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

## Not modelled, or simpler

- No IPv6: a socket to or on one of its addresses throws `SocketException`, as with a kernel that hasn't got it.
- Edge-triggered epoll and urgent data stop the run by name.
- `SO_LINGER` with a time does not wait.

In the code: `src/net/sockets.rs`, `src/os/calls.rs`, `src/net/mod.rs`, `src/jvm/native/net.rs`.
