# Steer your JUnit tests

A JUnit test that starts threads nearly always passes, even when the code is wrong. Run the test unchanged in a world. A script controls the thread order.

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

This test passes on nearly every run:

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

JUnit provides a standalone test runner in one jar: [`junit-platform-console-standalone`](https://central.sonatype.com/artifact/org.junit.platform/junit-platform-console-standalone). Pass it to the world as the main class, with your classes and libraries on the class path:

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

Starting JUnit takes about ten seconds here. `quick` and `kept` are [for that](tests.md#go-quickly-to-the-part-under-test): on the second run, the world is read from a file.

Names on the class path are relative to the first argument and separated by commas, so `"classes,lib/*.jar"` has to be written out.

## Trigger the failure

`count++` consists of a load and a store. Stop the first thread between them until the second thread finishes:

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

With this script, the test fails every time. `jvm.console` contains JUnit's full report, including the stack trace. When you fix the counter, the same script still reaches the store, and JUnit ends with 0. Assert that in a [test of your own](tests.md#test-both-the-fault-and-its-fix).

To find the right point, inspect the execution first. You can [step through it manually](debugger.md) with `python3 -m determino`, or use [VS Code](vs-code.md) with the same main class and arguments.
