# Script what a program starts

A program under test can start other programs with `ProcessBuilder`. If it starts `java`, a JVM starts on the same machine. For any other program, register a [scripted](several-processes.md#script-a-process) program at its path. Your script then controls each process that is started from it:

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

`terminate()` is `kill` without `-9`. The JVM then runs its shutdown hooks while the other threads keep running. Another thread may still be using whatever a hook closes:

```python
machine.processes[0].terminate()
world.run(hold=["time"])
print(machine.console.splitlines()[-1], machine.status)
```

```text
goodbye 143
```

Windows has no such signal. On Windows, `Process.destroy` ends a process immediately, just as `kill()` does. See [processes and signals](../reference/emulated/jvm.md#processes-and-signals) for what else is emulated.
