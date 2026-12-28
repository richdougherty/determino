# Run several processes

A machine can run more than one process. Its processes share one disk, one set of clocks, one network address, and one console. This program counts in a file, using a lock so that two processes cannot count at once:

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

## Kill the one that holds the lock

`machine.java` starts another JVM on the same machine. Stop the first process when it has the lock, hold it there, and let the second process run until it waits for the lock:

```python
import determino

world = determino.World()
machine = world.java("classes", "Counter", arguments=["first"])
world.run(until=machine.says("first has the lock"))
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

`kill()` is `kill -9`. Open files are closed and locks are released, and no program code runs: no `finally` blocks and no shutdown hooks. `first.status` is 137 on Linux and macOS, and 1 on Windows. `machine.console` contains what all processes wrote. `second.output` contains what one process wrote.

`machine.main`, `machine.begin`, and `machine.status` refer to the first process. Every process has these attributes too, such as `second.main`. `machine.threads` contains the threads of all processes.

## Script a process

The second process does not have to be a program you have. `machine.process` gives you a process that does what the script says, one kernel call at a time. This one takes the lock and writes half of a number:

```python
world = determino.World()
machine = world.java("classes", "Counter", arguments=["jvm"])
machine.put("/tmp/counter", b"41\n")

writer = machine.process("writer")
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

The lock kept the two processes apart while both lived. It says nothing about what a dead process left behind: the count went from 41 to 5, and no error reported it. Killed a moment earlier, the writer leaves an empty file, and `parseInt` throws. To fix both problems, write to a new file and move it over the old one with `ATOMIC_MOVE`.

Only what the process does next is scripted. Its files, locks, and sockets behave like those of any process. Calls that the kernel refuses raise Python's `OSError`, and the process continues.

## A client for a server

`world.machine` creates a Linux machine with nothing running on it. Its processes can act as clients for a server under test. This server accepts one connection at a time:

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

One client connects and says nothing. Another sends a request:

```python
world = determino.World()
server = world.java("classes", "Greeter", name="server")
world.run(until=server.says("listening"))
client = world.machine("client")

def connect(name):
    process = client.process(name)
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

The server waits forever, so use `hold=["time"]`. Without it, time advances until the run reaches its step limit.

## Calls that wait

A scripted process cannot wait in the middle of your script. A call that would have to wait raises `determino.NotReached`, and nothing happens. There are two other options:

```python
world = determino.World()
machine = world.machine("m")
one, two = machine.process("one"), machine.process("two")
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

For a program that starts other processes itself, see [script what a program starts](started-programs.md).

## Power failure

`machine.fail_power()` ends all processes, and only the first process restarts. The script starts the other processes itself with `machine.java`. For what the disk may keep, see [cut the power](power-cuts.md).

Tests in [Java](java.md) provide the same features as `Machine.java` and `Machine.process`.
