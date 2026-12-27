# Play what a program starts

A program under test can start others by `ProcessBuilder`. If it starts `java`, what comes is a JVM on the same machine. For anything else, say that the script [plays](several-processes.md) it:

```java
public class Report {
    public static void main(String[] args) throws Exception {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("goodbye")));
        Process dump = new ProcessBuilder("pg_dump", "shop").start();
        String all = new String(dump.getInputStream().readAllBytes());
        System.out.println(dump.waitFor() + ": " + all.length() + " characters");
        Thread.sleep(60_000);
    }
}
```

```python
import determino

world = determino.World()
machine = world.java("classes", "Report")
machine.program("/usr/bin/pg_dump")
world.run(hold=["time"])
dump = machine.processes[-1]
print(dump.command)
dump.file(1).write("half of it")     # 0 is its input, 1 its output, 2 its errors
dump.kill()
world.run(hold=["time"])
print(machine.console, end="")
```

```text
['pg_dump', 'shop']
137: 10 characters
```

## Ask it to end

`terminate()` is `kill` without `-9`. A JVM runs its shutdown hooks then, and the other threads go on beside them. Whatever a hook closes, some thread may still be using:

```python
machine.processes[0].terminate()
world.run(hold=["time"])
print(machine.console.splitlines()[-1], machine.status)
```

```text
goodbye 143
```

Windows has no such signal: there `Process.destroy` ends a process at once, as `kill()` does. What else is emulated is under [processes and signals](../reference/emulated/jvm.md#processes-and-signals).
