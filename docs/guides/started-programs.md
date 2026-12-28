# Script what a program starts

Use this page to control other programs that a program under test starts with `ProcessBuilder`, and to ask a process to end.

When your program starts another program with `ProcessBuilder`:

- **`java`**: a JVM starts on the same machine.
- **Any other program**: register a [scripted program](several-processes.md#control-a-scripted-process) at its path so your script controls each scripted process started from it.

In this example, `Report` adds a shutdown hook, starts `pg_dump`, reads its output, and sleeps:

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

This script registers `/usr/bin/pg_dump` as a scripted program, writes to its output, and kills the scripted process:

```python
import determino

world = determino.World()
machine = world.java("classes", "Report")
machine.register_program("/usr/bin/pg_dump")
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

## Ask a process to end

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
