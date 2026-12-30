# Run several processes

You can run multiple processes on the same machine to test how they share one disk, one set of clocks, one network address, and one console.

The examples below start with this Java program, which counts in a file and uses a lock so two processes cannot count at the same time:

```java
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;

public class Counter {
    public static void main(String[] args) throws IOException {
        Path lock = Path.of("/tmp/counter.lock"), count = Path.of("/tmp/counter");
        try (FileChannel file = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock held = file.lock()) {
            System.out.println(args[0] + " has the lock");
            int n = Files.exists(count) ? Integer.parseInt(Files.readString(count).trim()) : 0;
            Files.writeString(count, (n + 1) + "\n");
            System.out.println(args[0] + " counted " + (n + 1));
        }
    }
}
```

## Start and kill another JVM

Use `machine.java` to start another JVM on the same machine. In this script, `first` acquires the lock and stops. The script starts `second`, holds `first.main` so `second` runs until it waits for the lock, and then kills `first`:

```python
import determino

world = determino.World()
machine = world.java("classes", "Counter", arguments=["first"])
world.run(until=machine.outputs("first has the lock"))
first = machine.processes[0]
second = machine.java("Counter", arguments=["second"])
world.run(hold=[first.main])         # second goes as far as it can: it waits for the lock
first.kill()
world.run()
print(machine.console, end="")
print(second.status)
```

```text
first has the lock
second has the lock
second counted 1
0
```

Notes on `kill()` and machine attributes:

- **`kill()` is `kill -9`:** Open files are closed and locks are released, but nothing of the program runs: no `finally` block and no shutdown hook.
- **Exit status:** `first.status` is `137` on Linux and macOS, and `1` on Windows.
- **Console and process output:** `machine.console` has what all processes wrote, while a process's `output` (such as `second.output`) has what that one process wrote.
- **Process properties:** `machine.main`, `machine.begin`, and `machine.status` refer to the first process. Every process also has these (for example, `second.main`), and `machine.threads` has the threads of all processes.

## Control a scripted process

The second process does not have to be an existing program. `machine.scripted_process` creates a scripted process that executes one kernel call at a time as your script directs.

This script creates a scripted process (`writer`) that takes the lock, empties the counter file, and writes half of a number before being killed:

```python
world = determino.World()
machine = world.java("classes", "Counter", arguments=["jvm"])
machine.write_file("/tmp/counter", b"41\n")

writer = machine.scripted_process("writer")
writer.open("/tmp/counter.lock", "w").lock()
out = writer.open("/tmp/counter", "w")    # empties the file
out.write("4")                            # the first byte of 42

world.run()
print(repr(machine.console))              # the JVM waits for the lock
writer.kill()
world.run()
print(machine.console, end="")
```

```text
''
jvm has the lock
jvm counted 5
```

The lock kept the two processes apart while both lived, but it says nothing about what a dead process left behind: the count went from `41` to `5`, and no error reported it. Killed a moment earlier, `writer` leaves an empty file and `parseInt` throws. To fix both, write a new file and move it over the old one with `ATOMIC_MOVE`.

Only what the scripted process does next is directed by your script; its files, locks, and sockets behave like any process's. What the kernel refuses raises Python's `OSError`, and the process continues.

## Simulate clients for a server

`world.machine` creates a Linux machine on which nothing runs. Its scripted processes can act as clients of a server under test.

This Java server takes one connection at a time:

```java
import java.io.*;
import java.net.*;

public class Greeter {
    public static void main(String[] args) throws IOException {
        try (ServerSocket listening = new ServerSocket(7000)) {
            System.out.println("listening");
            while (true) {
                try (Socket s = listening.accept()) {
                    String name = new BufferedReader(new InputStreamReader(s.getInputStream())).readLine();
                    s.getOutputStream().write(("hello " + name + "\n").getBytes());
                }
            }
        }
    }
}
```

In the script below, one client connects and says nothing, while another asks properly. Passing `now=False` queues a call that would wait instead of running it immediately; `process.answer()` returns the result after `world.run()`, or raises `determino.NotReached` if the process is still waiting. The server waits forever, so the script passes `hold=["time"]` to `world.run`. Without it, time advances until the run reaches its step limit:

```python
world = determino.World()
server = world.java("classes", "Greeter", name="server")
world.run(until=server.outputs("listening"))
client = world.machine("client")

def connect(name):
    process = client.scripted_process(name)
    process.connect(7000, server, now=False)
    world.run(hold=["time"])
    return process, process.answer()

quiet, _ = connect("quiet")
ann, socket = connect("ann")
socket.write("ann\n")
socket.read(now=False)
world.run(hold=["time"])
try:
    print(ann.answer())
except determino.NotReached:
    print("ann still waits")
quiet.kill()
world.run(hold=["time"])
print(ann.answer())
```

```text
ann still waits
b'hello ann\n'
```

## Calls that wait

A scripted process cannot wait in the middle of your script. A call that would have to wait raises `determino.NotReached`, and nothing happens.

There are two alternatives:

- **`wait=False`:** Asks without waiting and returns immediately.
- **`now=False`:** Pauses the process before the call so `world.run()` executes it when it can. Call `answer()` afterwards to get the result, or catch `determino.NotReached` if it still waits.

```python
world = determino.World()
machine = world.machine("m")
one, two = machine.scripted_process("one"), machine.scripted_process("two")
held = one.open("/tmp/lock", "w")
held.lock()
wanted = two.open("/tmp/lock", "w")
print(wanted.lock(wait=False))       # ask, and don't wait
wanted.lock(now=False)               # two stands before the call
held.unlock()
world.run()                          # it does it when it can
print(two.answer())                  # what came of it; NotReached if it still waits
print(one.open("/tmp/lock").lock(shared=True, wait=False))
```

```text
False
True
False
```

For a program that starts others itself, see [script what a program starts](started-programs.md).

## Power cuts and Java tests

`machine.fail_power()` ends all processes, and only the first starts again. Your script must start the others itself with `machine.java`. For what the disk may keep, see [cut the power](power-cuts.md).

Tests in [Java](java.md) have the same features, as `Machine.java` and `Machine.scriptedProcess`.
