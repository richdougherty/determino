# Steer the JUnit tests that you have

A JUnit test that starts threads passes nearly always, also where the code is wrong. Run it in a world: it stays as it is, and a script says which thread goes when.

This class counts:

```java
public class Counter {
    private int count;

    void add() {
        count++;
    }

    int count() {
        return count;
    }
}
```

And this test passes, on nearly every run:

```java
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class CounterTest {
    @Test
    void twoThreadsCount() throws InterruptedException {
        Counter counter = new Counter();
        Thread first = new Thread(counter::add, "first");
        Thread second = new Thread(counter::add, "second");
        first.start();
        second.start();
        first.join();
        second.join();
        assertEquals(2, counter.count());
    }
}
```

## Start JUnit in the world

JUnit has a program of its own that runs tests, in one jar: [`junit-platform-console-standalone`](https://central.sonatype.com/artifact/org.junit.platform/junit-platform-console-standalone). Give it to the world as the main class, with your classes and libraries on the class path:

```python
import determino

def ready(test):
    """A world where JUnit has started and is about to call this test method."""
    world = determino.World()
    jvm = world.java(".", "org.junit.platform.console.ConsoleLauncher",
                     class_path="classes,junit-platform-console-standalone.jar",
                     arguments=["execute", "--select-method", test, "--disable-banner", "--disable-ansi-colors"])
    with jvm.quick():
        world.run(until=test.replace("#", "."), most=1_000_000_000)
    return world

world = determino.kept(ready, "CounterTest#twoThreadsCount")
```

JUnit's start takes some ten seconds here. `quick` and `kept` are [for that](tests.md#go-quickly-to-the-part-under-test): the second time the world is read from a file.

Names on the class path are relative to the first argument, with commas between them, so `"classes,lib/*.jar"` has to be written out.

## Go to the trouble

`count++` is a load and a store. Let the first thread stop between them until the second is through:

```python
jvm, = world.machines
first = jvm.begin("first").until("store Counter.count")
second = jvm.begin("second", hold=[first])
second.alone()
world.run()

print(next(line for line in jvm.console.splitlines() if "expected" in line and "=>" in line).strip())
print("JUnit ended with", jvm.processes[0].status)
```

```text
=> org.opentest4j.AssertionFailedError: expected: <2> but was: <1>
JUnit ended with 1
```

It fails so each time. `jvm.console` has JUnit's whole report, with the stack trace. When the counter is mended the same script still goes to the store, and JUnit ends with 0: assert that in a [test of your own](tests.md#hold-the-fault-and-its-mend).

A look around first helps to find the place: `python3 -m determino` [steps through it by hand](debugger.md), and so does [VS Code](vs-code.md), with the same main class and arguments.
