# determino

Deterministic JVM for reproducible Java testing and debugging.

determino runs compiled Java programs on an emulated JVM and machine, with its own operating system, memory model, disk, network, and clock. The same program takes the same steps on every run. Run it as you would with `java`, debug it forwards and backwards in time, or control threads, memory, and I/O from a test in Python, Java, or JavaScript. Use it to reproduce race conditions, weak-memory reorderings, and data loss after a crash, and keep them as regression tests.

On a normal JVM, such bugs might appear only once in a million runs. In this program, two people pay from the same till:

```java
public class Till {
    static int balance = 100;

    static void pay(int amount) {
        if (balance >= amount) {
            balance -= amount;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(() -> pay(80), "Ann");
        Thread bob = new Thread(() -> pay(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("left: " + balance);
    }
}
```

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")            # classes/ has Till.class, from `javac -g -d classes Till.java`
ann = jvm.begin("Ann").until("Till.pay:6")    # Ann has passed the balance check, before subtracting
world.run(hold=[ann])                          # Bob runs and pays while Ann is paused
print(ann.calls[0].raw_locals, jvm.static_field("Till.balance"))
world.run()                                    # Ann resumes and pays as well
print(jvm.console)
```

```text
{'amount': 80} 20
left: -60
```

Determino reads your compiled `.class` files and the JDK's class files, and interprets them inside a simulated machine; no real JVM runs. Threads, memory, disks, clocks, and the network are all simulated state that your script can inspect, snapshot, and resume from.

## Capabilities

| | |
|---|---|
| [Pause any thread at a specific line](docs/tutorial.md) while others continue | `ann.until("Till.pay:6")` |
| [Simulate out-of-order loads and stores](docs/guides/memory-order.md) under x86, ARM, and POWER memory models | `memory="arm"` |
| [Simulate power cuts](docs/guides/power-cuts.md) and inspect each state that ext4, btrfs, or APFS could leave on disk | `jvm.after_power_cuts("/data")` |
| [Run a cluster](docs/guides/several-machines.md), partition the network, and skew clocks | `world.disconnect(a, b)` |
| Emulate [macOS](docs/reference/emulated/macos.md) or [Windows](docs/reference/emulated/windows.md) from any host OS, using a JDK for that platform | `jdk="jdk-21-windows"` |
| [Run multiple processes](docs/guides/several-processes.md) on one machine and kill any of them mid-operation | `process.kill()` |
| [Trigger OOM errors](docs/guides/failures.md) or GC pauses at arbitrary points | `thread.fail()` |
| [Simulate JIT compilation](docs/guides/compiled-code.md) and C2-style load/store reordering on a method | `jvm.compile("Cache.get")` |
| [Run a program as `java` does](docs/guides/java-command.md), with your real files, network and clock, and record it to step back through | `determino-java --save run.json -jar app.jar` |
| [Step through execution interactively](docs/guides/debugger.md), including stepping backwards. The [tour](docs/guides/debugger-tour.md) shows a session screen by screen | `python3 -m determino classes Till` |

Control scripts can be written in Python or [in Java](docs/guides/java.md).

## Current support

<!-- what works: written by scripts/what_works.py -->
| | ✅ done | 🟡 in part | ⬜ not started |
|---|---|---|---|
| [Java versions](docs/features.md#java-versions) | 21, 25 | 17, 28 (early access) | 8, 11 |
| [JVMs](docs/features.md#jvms) | HotSpot (OpenJDK, Temurin, Corretto and others) | OpenJ9 (Semeru) | GraalVM's compiler, Native Image, Android |
| [Processors and memory models](docs/features.md#processors-and-memory-models) | Sequential, x86-64, ARM64, ARMv7, POWER, s390x, Views | Java access modes (JAM), RISC-V | Java's own memory model |
| [Operating systems](docs/features.md#operating-systems) | Linux | macOS, Windows | 32-bit Windows |
| [Libraries and applications](docs/software.md) | 141, among them Spring Boot, Kafka, Netty and Hibernate; tests steer 45 of them into rare moments | |  |
<!-- end -->

See [the feature matrix and roadmap](docs/features.md) for full details on JVM features, OS support, and upcoming work.

## Install

Determino runs on Linux and macOS (x86-64 and ARM) and on Windows (x86-64). You need:

- Python 3.9 or later, or Java 17 or later for the [Java library](docs/guides/java.md)
- JDK 21 or 25 (tested with 21.0.13 and 25.0.5), or 17 on Linux, pointed to by `JAVA_HOME` (only its class files are read; the host JDK itself is never executed)

```sh
pip install determino
```

PyPI has only some of the versions. For the latest, download the wheel for your system from the [releases page](https://github.com/richdougherty/determino/releases) and run `pip install determino-*.whl`.

To build from source instead, install [Rust](https://rustup.rs) 1.88 or later and run `pip install ./python` in a checkout. It takes a few minutes. Once installed, start with the [tutorial](docs/tutorial.md).

## Limitations

- **No automatic search.** A script defines one specific execution order. A passing run tells you only that this schedule passed and says nothing about other schedules.
- **Incomplete emulation.** Unimplemented native methods or OS features stop execution with a `NotModelled` error naming what is missing rather than silently skipping it. The ones you may meet first are third-party JNI libraries (unless [a script supplies their functions](docs/guides/native-libraries.md)), `java.awt` rendering, and, in an isolated world, spawning anything but `java`. See [the limits reference](docs/reference/limits.md).
- **Interpreter speed.** Execution runs at roughly 10 million bytecodes per second.
- **Unstable API.** Determino 0.7+ is under active development and APIs will change. If you want automated schedule exploration inside a real JVM today, use determino 0.4 on the [`0.4`](https://github.com/richdougherty/determino/tree/0.4) branch.

See [How it works, and how far to trust it](docs/explanation/how-it-works.md) for details on accuracy and validation against real JVMs.

## Bugs found

Building and testing determino has turned up 234 bugs in 49 other projects, including Netty, OpenJDK, Apache Pekko, H2, Quartz, RxJava, Spring Framework, and Spring Kafka. 37 are fixed, reported, or previously known, and the rest are waiting to be reported. See [the findings list](docs/findings.md) (issues that might be security-relevant are only counted there).

## More

[Documentation](docs/README.md) · [Findings](docs/findings.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md) · [Apache License 2.0](LICENSE) ([notices](NOTICE))
