# Run several machines

Run multiple Java programs on separate machines in one world, control their network and clocks, and reuse a started cluster across tests.

A world can have multiple machines, each with its own disk, clocks, and program. Machines find each other by name.

## Connect a client and server

In the following Java example, `Talk` runs as either a server or a client. The server listens on port 7000 and writes `"hello"` to each connection, while the client connects to `"server"` with a five-second timeout:

```java
import java.io.*;
import java.net.*;

public class Talk {
    public static void main(String[] args) throws IOException {
        if (args[0].equals("server")) {
            try (ServerSocket listening = new ServerSocket(7000)) {
                System.out.println("listening");
                while (true) {
                    try (Socket s = listening.accept()) {
                        s.getOutputStream().write("hello\n".getBytes());
                    }
                }
            }
        }
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("server", 7000), 5_000);
            System.out.println(new BufferedReader(new InputStreamReader(s.getInputStream())).readLine());
        } catch (SocketTimeoutException e) {
            System.out.println("no answer");
        }
    }
}
```

Start both machines in `determino.World()`, run until the server prints `"listening"`, copy `world` to `before`, and run until the client prints `"hello"`:

```python
import determino

world = determino.World()
server = world.java("classes", "Talk", name="server", arguments=["server"])
world.run(until=server.outputs("listening"))
client = world.java("classes", "Talk", name="client", arguments=["client"])
before = world.copy()
world.run(until=client.outputs("hello"))
print(client.console)
```

```text
hello
```

## Cut the network

Use `disconnect` on `before` to disconnect `server` and `client`. The client times out and prints `"no answer"`:

```python
server, client = before.machines
before.disconnect(server, client)
before.run(until=client.outputs("no answer"))
print(client.console)
```

```text
no answer
```

The five-second connection timeout passes immediately. When all threads wait, the clocks advance to the next event that is due.

Other network controls:

- `world.reconnect(a, b)` removes the cut between `a` and `b`.
- `world.partition([a, b], [c])` cuts every link between machines of different groups, and `world.heal()` removes every cut. A machine in no group is alone.
- `before.step("cut 0/1")` cuts one direction only, from machine 0 to machine 1.
- `world.lossy = True` allows a datagram to be lost, duplicated, or delayed.

## Add latency

`set_latency` sets how long traffic between two machines takes in each direction. In this example, a round trip takes 6 seconds, so the client's five-second connection timeout ends first:

```python
world = determino.World()
server = world.java("classes", "Talk", name="server", arguments=["server"])
world.run(until=server.outputs("listening"))
client = world.java("classes", "Talk", name="client", arguments=["client"])
world.set_latency(server, client, 3)
world.run(until=client.outputs("no answer"))
print(client.console)
```

```text
no answer
```

With a latency of 0.05 seconds, the client connects after 100 milliseconds of machine time. Use a latency when a program's timeouts, retries, or measured round trips matter. To deliver one message late, hold it instead, as below.

## Hold data in transit

Call `world.run(hold=["network"])` to hold sent data in transit. `world.possible_steps()` then lists an `arrive` step for each connection, and a `reset` can overtake earlier sent data. See [network](../reference/emulated/network.md).

## Control clocks

Advance or shift a machine's clock:

```python
server.advance_clock(3)                            # both its clocks jump three seconds ahead
server.shift_wall_clock(-60)                       # its wall clock goes back by a minute
server.set_wall_clock("2028-02-29T23:59:50Z")      # or to a time of day
```

No threads run during these calls. To advance time on every machine while the program runs, call `world.advance_time(60)`. Pass `drift={server: 100}` to run the server's clocks 100 parts per million fast during that interval.

## Step from one event to the next

`world.pending_events()` lists everything waiting on a clock: thread sleeps and timeouts, data in transit on a slow link, and delayed replies from a [simulated server](played-server.md). `world.advance_to_next_event()` advances all clocks to the earliest pending event without running any thread. With a one-second latency, this shows the client's connection step by step:

```python
world = determino.World()
server = world.java("classes", "Talk", name="server", arguments=["server"])
world.run(until=server.outputs("listening"))
client = world.java("classes", "Talk", name="client", arguments=["client"])
world.set_latency(server, client, 1)
world.run(hold="time")
while "hello" not in client.console:
    print(world.advance_to_next_event())
    world.run(hold="time")
```

```text
in 2 s, machine 1: data, arrive 1/2/0 10.0.0.2:32768 requests connection to 10.0.0.1:7000
in 1 s, machine 1: data, arrive 1/2/0 from 10.0.0.2:32768 to 10.0.0.1:7000 connection established
in 1 s, machine 0: data, arrive 0/3/0 from 10.0.0.1:7000 to 10.0.0.2:32768 "hello\n" the end
```

Exit such a loop on a program condition. In a JVM there is always a pending event because the JDK's `Common-Cleaner` thread wakes every minute.

Between two events you can inspect the world, hold a thread, or shift one machine's clock to alter the order of events across machines.

Time does not advance while any thread can run. A program that computes until 200 ms elapse will never finish. Give its machine a `pace`, which is the number of nanoseconds each step takes. A value of 10 or 20 works.

## Start a cluster once

Starting a cluster may take a minute. Start it once, call `world.save("cluster")`, and load it in each test with `World.load`. [examples/clusters/](../../examples/clusters) contains ZooKeeper and Kafka examples.
