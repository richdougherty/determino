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
- `machine.look("net")` shows sockets, pipes, epoll watches, what travels and what is cut.

## Outcomes that can be reached

A test program (`Connections`) is steered to each outcome of: a close with something unread; a write to a closed end
(it goes well until the reset is back); a read that sleeps while another thread closes its socket; a listener closed
with a connection that nobody accepted; one that comes in the middle of its listener's close, and reads a plain end as
if it had been served (the step `shut`, on Linux); a long write ended by a reset. Real JDK 21 showed several of these outcomes.

## Buffers

A sender's kernel keeps 3,781,280 bytes and a receiver 128,000, as measured on Linux 6.18; with writes of another length
4,242,592 bytes in all were seen too. Buffer-size options are remembered but do not change the room.

macOS and Windows have their own sizes and rules: see [macos.md](macos.md) and [windows.md](windows.md).

## Not modelled, or simpler

- No IPv6: a socket to or on one of its addresses throws `SocketException`, as with a kernel that hasn't got it.
- Edge-triggered epoll, joining multicast groups, urgent data and `isReachable` stop the run by name.
- `SO_LINGER` with a time does not wait.
- Buffer-size options do not change the room.

In the code: `src/net/sockets.rs`, `src/os/calls.rs`, `src/net/mod.rs`, `src/jvm/native/net.rs`.
