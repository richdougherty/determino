# Write tests in Java

The Java library provides the same features as the Python library. Your test runs on your own JVM (version 17 or later). The program under test runs from its class files on the emulated machine.

```java
import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.world.*;
import org.junit.jupiter.api.Test;

class TillTest {
    @Test
    void twoCanPayAtOnce() {
        try (World world = new World()) {
            Machine jvm = world.java("target/classes", "Till").start();
            EmulatedThread ann = jvm.begin("Ann").until(Point.line("Till.pay", 6));
            world.run().hold(ann).go();
            assertEquals(20L, jvm.get("Till.balance"));
            world.run().go();
            assertEquals("left: -60", jvm.console().strip());
        }
    }
}
```

You can also place the program inside the test as its own class with a `main` method. It then has the test's class path, including libraries:

```java
class TillTest {
    static class Till {
        static long balance = 100;

        static void pay(long sum) {
            if (balance >= sum) {
                balance -= sum;
            }
        }

        public static void main(String[] args) throws Exception {
            Thread ann = new Thread(() -> pay(80), "Ann");
            Thread bob = new Thread(() -> pay(80), "Bob");
            ann.start();
            bob.start();
            ann.join();
            bob.join();
            System.out.println("left: " + balance);
        }
    }

    @Test
    void oneCanOverwriteWhatTheOtherPaid() {
        try (World world = new World()) {
            Machine jvm = world.java(Till.class).start();
            EmulatedThread ann = jvm.begin("Ann").until(Point.store("TillTest$Till.balance"));
            world.run().hold(ann).go();
            world.run().go();
            assertEquals("left: 20", jvm.console().strip());
        }
    }
}
```

The program does not see fields held by the test. It runs from the class files on another machine.

## Build it

```sh
make java PROFILE=release
```

This command requires Rust and a JDK. It runs the library's tests and produces `java/target/determino.jar`. The JAR contains the native library for this platform. Add it to the test's class path. JDK 24 and later print a warning unless started with `--enable-native-access=ALL-UNNAMED`.

## From Python to Java

| Python | Java |
|---|---|
| `world.java("classes", "Main", memory="x86")` | `world.java("classes", "Main").memory("x86").start()` |
| `thread.until("Main.run:9")` | `thread.until(Point.line("Main.run", 9))` |
| `thread.until("store Main.done")` | `thread.until(Point.store("Main.done"))` |
| `jvm.begin("worker")`, `jvm.begin_all("a", "b")` | `jvm.begin("worker")`, `jvm.beginAll("a", "b")` |
| `world.run(hold=[a], until=p)` | `world.run().hold(a).until(p).go()` |
| `world.run(hold=["disk"])`, also `"network"`, `"time"` | `world.run().holdDisk().go()`, `holdNetwork()`, `holdTime()` |
| `jvm.static("Main.count")` | `jvm.get("Main.count")` |
| `jvm.compile("Main.run", place=1)` | `jvm.compile("Main.run", "place=1")` |
| `jvm.java("Other", arguments=["a"])`, `process.kill()` | `jvm.java("Other").arguments("a").start()`, `process.kill()` |
| `p = jvm.process("backup")`, `f = p.open("/tmp/x", "w")` | `p = jvm.process("backup")`, `f = p.act(Act.open("/tmp/x", "w"))` |
| `f.lock(now=False)`, later `p.answer()` | `p.leave(lock)` with `lock = Act.lock(f, 0, 1, false)`, later `p.answer(lock)` |
| `world.copy()` | `world.copy()`; close each |

See the Javadoc for the rest of the API. It also includes `afterPowerCuts`, a list of what a power cut could leave.
