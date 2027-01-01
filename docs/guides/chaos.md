# Run a program under chaos

Chaos is one of the [run policies](run-policy.md), which decide what happens next wherever a script doesn't.

A real computer usually runs a program in much the same way each time. Some things that Java and the operating system allow almost never occur, so code can depend on them not occurring. A run with `chaos` makes them common, while everything it does stays legal: a correct program still completes with a correct result.

This program assumes that one `read` returns the whole message, and that `park` returns only after `unpark`. Java promises neither:

```java
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.locks.LockSupport;

public class Hasty {
    static volatile boolean ready;

    public static void main(String[] args) throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             Socket out = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
             Socket in = server.accept()) {
            out.getOutputStream().write("the whole message".getBytes());
            byte[] buffer = new byte[100];
            System.out.println(new String(buffer, 0, in.getInputStream().read(buffer)));
        }
        Thread main = Thread.currentThread();
        new Thread(() -> {
            ready = true;
            LockSupport.unpark(main);
        }).start();
        LockSupport.park();
        System.out.println("ready: " + ready);
    }
}
```

Pass a seed as `chaos`:

```python
import determino

for seed in range(4):
    world = determino.World()
    jvm = world.java("classes", "Hasty")
    world.run(chaos=seed)
    print(seed, jvm.console.splitlines())
```

With one build of JDK 21, this prints:

```console
0 ['th', 'ready: false']
1 ['th', 'ready: true']
2 ['t', 'ready: true']
3 ['the whole message', 'ready: true']
```

With seed 0 the first read returned two bytes, and `park` returned before the other thread had set `ready`. Another version or build of the JDK takes other steps, so its seeds give other runs.

The same seed on the same world with the same JDK always gives the same run. Once a seed shows a problem, set `world.history = True` and step backwards from the failure, or use the seed again with `until` to stop at a point on the way. If you run on from that point, the threads take new turns.

## What changes

| Part | Under chaos |
|---|---|
| Threads | The next thread is random. Turns last from one step to over 100,000, and sometimes one thread gets no turn while others can run |
| Memory | Stores stay in the store buffer longer. On Arm and POWER, loads and stores are reordered, and a load can return an older value |
| Network | Data arrives late and in pieces. Datagrams overtake each other |
| Reads and writes | Some transfer fewer bytes than the program asked for |
| Waits | `park` and `Object.wait` sometimes return for no reason. Timed waits and sleeps last longer than asked, and all threads sometimes pause for up to 16 ms |
| Garbage collection | With `gc=True`, collections run at random points |

To keep some parts as in a usual run, name them: `world.run(policy=determino.Policy.chaos(7, threads="round-robin", memory="per-round"))`. Or randomize single parts: `determino.Policy(network="random", seed=7)`.

Chaos never causes an error: no lost connection, full disk, or power failure. To add these, combine it with [failures you trigger yourself](failures.md). Everything it holds back happens eventually, so no thread waits forever for its turn.

A run under chaos is not a search. It does not look for the order that breaks a program, and a run without a problem does not show that there is none. To test a race you suspect, [steer the threads](tests.md) to it.

## From Java, the command line, and the debugger

In Java:

```text
world.run().chaos(1).go();
```

With [`determino-java`](java-command.md), also for a program that uses this computer's files and network:

```text
determino-java --chaos 1 -cp classes Hasty
```

In the [debugger](debugger.md), `chaos 1` applies to each `continue` from then on, until `chaos off`.

In a program that uses this computer, the clock and the network are real, so the same seed does not repeat the run. Chaos then affects threads, memory, waits, and the size of reads and writes.
