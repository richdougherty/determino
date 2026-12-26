# Run several machines

A world can have many machines, each with its own disk, clocks and program. They find each other by name.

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

The five seconds of the connection's limit went by in no time: when all threads wait, the clocks go on to the next thing that is due.

`world.mend(a, b)` heals the cut. `before.step("cut 0/1")` cuts one way only, from machine 0 to machine 1. With `world.lossy = True` a datagram can be lost, doubled or late.

## Let each byte travel by itself

`world.run(hold=["network"])` leaves what was sent on its way. `world.can()` then has an `arrive` step for each connection, and a `reset` can overtake what was sent before it: see [network](../reference/emulated/network.md).

## Clocks

```python
server.tick(3)          # three seconds go by, on this machine alone
server.shift_clock(-60)  # somebody puts its wall clock back by a minute
```

Time stands still while any thread can go on. A program that computes until 200 ms are over would never end: give its machine a `pace`, the nanoseconds that each step takes. 10 or 20 do.

## Start a cluster once

A cluster may take a minute to come up. Bring it up once, `world.save("cluster")`, and let each test `World.load` it. [clusters/](../../clusters) has ZooKeeper and Kafka as examples.
