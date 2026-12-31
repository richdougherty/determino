# Steer your JUnit tests

Control the thread order of an existing JUnit test without changing its Java code. A JUnit test that starts threads nearly always passes, even when the code is wrong. Run the test unchanged in a `determino` world, where a script controls the thread order of the program.

## Example: Counter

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

This test starts two threads (`"first"` and `"second"`), joins them, and checks the count. It passes on nearly every run:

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

JUnit provides a standalone test runner in one jar: [`junit-platform-console-standalone`](https://central.sonatype.com/artifact/org.junit.platform/junit-platform-console-standalone). Pass `org.junit.platform.console.ConsoleLauncher` to `world.java` as the main class, with your classes and libraries on the class path, then run until JUnit is about to call your test method:

```python
import determino

def ready(test):
    """A world where JUnit has started and is about to call this test method."""
    world = determino.World()
    jvm = world.java(".", "org.junit.platform.console.ConsoleLauncher",
                     class_path="classes,junit-platform-console-standalone.jar",
                     arguments=["execute", "--select-method", test, "--disable-banner", "--disable-ansi-colors"])
    with jvm.fast_forward():
        world.run(until=test.replace("#", "."), max_steps=1_000_000_000)
    return world

world = determino.cached(ready, "CounterTest#twoThreadsCount")
```

Note two details about this setup:

- **Faster restarts:** Starting JUnit takes about ten seconds here. `fast_forward` and `kept` are [for that](tests.md#go-quickly-to-the-code-under-test): on the second run, the world is read from a file.
- **Class path format:** Names on the class path are relative to the first argument and separated by commas, so `"classes,lib/*.jar"` has to be written out.

## Trigger the failure

`count++` consists of a load and a store. Stop the `"first"` thread between them (at `"store Counter.count"`) and hold it there until `"second"` finishes:

```python
jvm, = world.machines
first = jvm.begin("first").until("store Counter.count")
second = jvm.begin("second", hold=[first])
second.run_alone()
world.run()

print(next(line for line in jvm.console.splitlines() if "expected" in line and "=>" in line).strip())
print("JUnit ended with", jvm.processes[0].status)
```

```text
=> org.opentest4j.AssertionFailedError: expected: <2> but was: <1>
JUnit ended with 1
```

With this script, the test fails every time. `jvm.console` contains JUnit's full report, including the stack trace. When you fix the counter, the same script still reaches the store, and JUnit ends with 0. Assert that in a [test of your own](tests.md#test-both-the-fault-and-its-fix).

## Find a stopping point

To find the right stopping point for your script, inspect the execution first. You can [step through it manually](debugger.md) with `python3 -m determino`, or use [VS Code](vs-code.md) with the same main class and arguments.
