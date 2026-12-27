# Run several processes

A machine can run more than one process. They have one disk, one set of clocks, one network address and one console between them. Here is a program that counts in a file, with a lock so that two can't count at once:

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

`machine.java` starts another JVM on the same machine. Stop the first when it has the lock, hold it there, and let the second run into it:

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

`kill()` is `kill -9`. The files are closed and the locks let go, but nothing of the program runs: no `finally`, no shutdown hook. `first.status` is 137 on Linux and macOS, and 1 on Windows. `machine.console` has what all processes wrote, `second.output` what one wrote.

`machine.main`, `machine.begin` and `machine.status` are about the first process. A process has these too, as `second.main`. `machine.threads` has the threads of all.

## Play a process yourself

The second process doesn't have to be a program that you have. `machine.process` gives one that does what the script says, one call of the kernel's at a time. This one takes the lock and writes half of a number:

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

The lock kept the two apart while both lived. It says nothing about what a dead process left behind: the count went from 41 to 5, and no error told of it. Killed a moment earlier, the writer leaves an empty file, and `parseInt` throws. To mend both, write a new file and move it over the old one with `ATOMIC_MOVE`.

Only what the process does next is made up. Its files, locks and sockets are as any process's. What the kernel refuses is Python's `OSError`, and the process goes on.

## A client for a server

`world.machine` is a Linux machine on which nothing runs. Its processes can be the clients of a server under test. This server takes one connection at a time:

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

One client connects and says nothing. Another asks properly:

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

The server waits for ever, so `hold=["time"]`: without it, time goes on until the run's step limit.

## Calls that wait

A played process can't wait in the middle of your script. A call that would have to wait raises `determino.NotReached`, and nothing has happened. There are two other ways:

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

## The power

`machine.fail_power()` ends all processes, and only the first starts again. The script starts the others itself, with `machine.java`. For what the disk may keep, see [cut the power](power-cuts.md).

A program can't start a process itself: `ProcessBuilder` [stops the run](../reference/limits.md). Tests in [Java](java.md) have the same, as `Machine.java` and `Machine.process`.
