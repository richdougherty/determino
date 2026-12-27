# Write tests in Java

The Java library does the same as the Python one. The test runs on your own JVM, from 17 on; the program that it is about runs on the emulated machine, from its class files.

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

## Build it

```sh
make java PROFILE=release
```

needs Rust and a JDK, runs the library's tests, and leaves `java/target/determino.jar`. The jar has the native library for this kind of computer in it. Put it on the test's class path; JDK 24 and later warn unless they are started with `--enable-native-access=ALL-UNNAMED`.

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

Its javadoc has the rest. A list of what a power cut could leave, `afterPowerCuts`, is there too.
