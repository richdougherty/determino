# Run several machines

A world can have multiple machines, each with its own disk, clocks, and program. Machines find each other by name.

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

```python
import determino

world = determino.World()
server = world.java("classes", "Talk", name="server", arguments=["server"])
world.run(until=server.says("listening"))
client = world.java("classes", "Talk", name="client", arguments=["client"])
before = world.copy()
world.run(until=client.says("hello"))
print(client.console)
```

```text
hello
```

## Cut the network

```python
server, client = before.machines
before.cut(server, client)
before.run(until=client.says("no answer"))
print(client.console)
```

```text
no answer
```

The five-second connection timeout passes immediately. When all threads wait, the clocks advance to the next event that is due.

`world.mend(a, b)` removes the cut. `before.step("cut 0/1")` cuts one direction only, from machine 0 to machine 1. With `world.lossy = True`, a datagram can be lost, duplicated, or delayed.

## Let each byte travel by itself

`world.run(hold=["network"])` holds sent data in transit. `world.can()` then lists an `arrive` step for each connection, and a `reset` can overtake earlier sent data. See [network](../reference/emulated/network.md).

## Clocks

```python
server.tick(3)          # three seconds go by, on this machine alone
server.shift_clock(-60)  # somebody puts its wall clock back by a minute
```

Time does not advance while any thread can run. A program that computes until 200 ms elapse will never finish. Give its machine a `pace`, which is the number of nanoseconds each step takes. A value of 10 or 20 works.

## Start a cluster once

Starting a cluster may take a minute. Start it once, call `world.save("cluster")`, and have each test load it with `World.load`. [clusters/](../../clusters) contains ZooKeeper and Kafka examples.
