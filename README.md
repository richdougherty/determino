# determino

An emulated machine that runs real Java programs one step at a time, in the order you say.

Some faults show once in a million runs: two threads in an unlucky order, a power cut between two writes, a load that the processor did early. With determino a script takes the program straight there, and the same script gives the same run each time.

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
ann = jvm.begin("Ann").until("Till.pay:6")    # she has seen that there is enough
world.run(hold=[ann])                          # Bob pays meanwhile
print(ann.calls[0].names, jvm.static("Till.balance"))
world.run()                                    # now she pays too
print(jvm.console)
```

```text
{'amount': 80} 20
left: -60
```

These are your class files and the JDK's, but no JVM runs them. Threads, memory, disk, clocks and network are all data that the script can look at, copy and go on from.

## What you can do with it

| | |
|---|---|
| [Hold a thread at any line](docs/tutorial.md) while the others go on | `ann.until("Till.pay:6")` |
| [See stores and loads out of order](docs/guides/memory-order.md), as x86, ARM and POWER processors do them | `memory="arm"` |
| [Cut the power](docs/guides/power-cuts.md) and get each state that ext4, btrfs or APFS could leave | `jvm.after_power_cuts("/data")` |
| [Run a cluster](docs/guides/several-machines.md), cut its network and set its clocks | `world.cut(a, b)` |
| Be a [Mac](docs/reference/emulated/macos.md) or a [Windows](docs/reference/emulated/windows.md) computer, whatever yours is, with the files of a JDK for that system | `jdk="jdk-21-windows"` |
| [Run several processes](docs/guides/several-processes.md) on one machine, and kill one in the middle | `process.kill()` |
| [Let memory run out](docs/guides/failures.md), or a collection come, at the worst moment | `thread.fail()` |
| [Compile a method](docs/guides/compiled-code.md) as HotSpot's C2 may, with its loads and stores moved | `jvm.compile("Cache.get")` |
| [Debug by hand](docs/guides/debugger.md), and go back | `python3 -m determino classes Till` |

Tests can be written in Python or [in Java](docs/guides/java.md).

## What works

<!-- what works: written by scripts/what_works.py -->
| | ✅ done | 🟡 in part | ⬜ not started |
|---|---|---|---|
| [Java versions](docs/features.md#java-versions) | 21, 25 |  | 8, 11, 17, 26 and later |
| [JVMs](docs/features.md#jvms) | HotSpot (OpenJDK, Temurin, Corretto and others) | OpenJ9 (Semeru) | GraalVM's compiler, Native Image, Android |
| [Processors and memory models](docs/features.md#processors-and-memory-models) | Sequential, x86-64, ARM64, ARMv7, POWER, Views | Java access modes (JAM) | Java's own memory model, RISC-V, s390x |
| [Operating systems](docs/features.md#operating-systems) | Linux | macOS, Windows | 32-bit Windows |
| [Libraries and applications](docs/software.md) | 124, among them Spring Boot, Kafka, Netty and Hibernate; tests steer 45 of them into rare moments | | Mockito 5, JaCoCo |
<!-- end -->

[What works, and what is still to do](docs/features.md) goes through it all, from threads and disks to debuggers, and has the plan for what comes next.

## Install

It runs on Linux and macOS, on x86-64 and ARM, and on Windows on x86-64. You need [Rust](https://rustup.rs) 1.88 or later, Python from 3.9 on, and a JDK 21 or 25 with a recent update (21.0.13 and 25.0.5 are tested), named by `JAVA_HOME`. Its class files are read; it never runs.

```sh
pip install ./python
```

This builds determino from this checkout, which takes some minutes. Then start with the [tutorial](docs/tutorial.md).

## What it doesn't do

- **It doesn't search.** A script says who goes how far, and you learn about that one run. A run without a fault says nothing about other orders.
- **Not all is emulated.** What isn't stops the run with `NotModelled` and its name; it is never skipped in silence. Native libraries, drawing with `java.awt` and starting programs other than `java` are the ones you may meet first: [the list](docs/reference/limits.md).
- **It is slow**, some ten million bytecodes a second.
- **It is young.** Names will change. For work today, use determino 0.4 on the [`0.4`](https://github.com/richdougherty/determino/tree/0.4) branch: it tests your code inside a real JVM and searches through orders by itself.

[How it works, and how far to trust it](docs/explanation/how-it-works.md) says how the machine is held against real JVMs.

## What it has found

234 bugs in 49 projects, among them Netty, OpenJDK, Apache Pekko, H2, Quartz, RxJava, Spring Framework and Spring Kafka. 37 of them are fixed, reported or known, and the others still have to be reported. [The list](docs/findings.md) has a line for each. Those that might be relevant to security are only counted there.

## More

[Documentation](docs/README.md) · [What it has found](docs/findings.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md) · [Apache License 2.0](LICENSE), with [notices](NOTICE)
