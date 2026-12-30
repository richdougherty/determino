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
server.advance_time(3)          # three seconds go by, on this machine alone
server.shift_clock(-60)  # somebody puts its wall clock back by a minute
```

Time does not advance while any thread can run. A program that computes until 200 ms elapse will never finish. Give its machine a `pace`, which is the number of nanoseconds each step takes. A value of 10 or 20 works.

## Start a cluster once

Starting a cluster may take a minute. Start it once, call `world.save("cluster")`, and load it in each test with `World.load`. [examples/clusters/](../../examples/clusters) contains ZooKeeper and Kafka examples.
