# What works, and what is still to do

<!-- Written by scripts/what_works.py from features.toml. -->

**Done** means that a Java program can be led through what it could meet there, and that programs which use it gave what a real JVM gives, or what the documents say. If a script has to play the other side, that counts. It doesn't mean that no fault is left. What isn't there stops the run by its name, or is told under [what isn't emulated](reference/limits.md).

| | ✅ done | 🟡 in part | ⬜ not started | ❔ not tried | ➖ out of scope |
|---|---|---|---|---|---|
| [Java versions](#java-versions) | 2 |  | 4 |  |  |
| [Processors and memory models](#processors-and-memory-models) | 6 |  | 4 |  |  |
| [Operating systems](#operating-systems) | 1 | 2 | 1 |  |  |
| [Libraries and applications](software.md) | 124 |  | 2 |  |  |
| [JVMs](#jvms) | 1 | 1 | 3 |  |  |
| [The language and its class files](#the-language-and-its-class-files) | 7 | 2 |  | 1 |  |
| [Threads](#threads) | 7 |  |  |  |  |
| [Memory and the collector](#memory-and-the-collector) | 4 |  | 1 |  |  |
| [The JDK's library](#the-jdks-library) | 12 | 3 | 7 |  |  |
| [Compilers](#compilers) | 3 | 5 | 1 |  |  |
| [Files and disks](#files-and-disks) | 2 | 3 | 4 |  |  |
| [The world around](#the-world-around) | 7 | 2 |  |  | 1 |
| [Finding the order that breaks](#finding-the-order-that-breaks) | 4 |  | 5 |  |  |
| [Using it](#using-it) | 4 |  | 5 |  |  |

## Java versions

| | | |
|---|---|---|
| ⬜ | 8 | no `lib/modules`: another way to start |
| ⬜ | 11 | another start and other native methods |
| ⬜ | 17 | the nearest of these |
| ✅ | 21 |  |
| ✅ | 25 |  |
| ⬜ | 26 and later |  |

## Processors and memory models

More: [memory](reference/emulated/memory.md).

| | | |
|---|---|---|
| ✅ | Sequential | nothing out of order |
| ✅ | x86-64 |  |
| ✅ | ARM64 | four kinds, by what HotSpot makes of a program |
| ✅ | ARMv7 | 32 bits |
| ✅ | POWER |  |
| ✅ | Views | a model weaker than x86, for a quick look |
| ⬜ | Java access modes (JAM) | what `java.util.concurrent` is written for: plain, opaque, acquire and release, volatile |
| ⬜ | Java's own memory model | every order that Java allows, on whatever processor |
| ⬜ | RISC-V |  |
| ⬜ | s390x |  |

## Operating systems

Each can be emulated on any computer. More: [macOS](reference/emulated/macos.md), [Windows](reference/emulated/windows.md).

| | | |
|---|---|---|
| ✅ | Linux |  |
| 🟡 | macOS | no half-seen writes, no full disk |
| 🟡 | Windows | no symbolic links, half-seen writes or full disk |
| ⬜ | 32-bit Windows |  |

## JVMs

Whose behaviour is emulated, where Java leaves it open or a JVM differs from the specification.

| | | |
|---|---|---|
| ✅ | HotSpot (OpenJDK, Temurin, Corretto and others) |  |
| 🟡 | OpenJ9 (Semeru) | its monitors, references and messages, for Linux; not its compiler. More: [OpenJ9](reference/emulated/openj9.md) |
| ⬜ | GraalVM's compiler |  |
| ⬜ | Native Image |  |
| ⬜ | Android |  |

## The language and its class files

| | | |
|---|---|---|
| ✅ | All bytecodes |  |
| ✅ | Verifier | the message of a `VerifyError` is shorter |
| ✅ | Lambdas, method references, string concatenation |  |
| ✅ | Records, sealed classes, enums |  |
| ✅ | Patterns in switch and instanceof |  |
| 🟡 | Modules | a program can't itself be started as a module |
| 🟡 | Class loaders of a program's own | loader constraints aren't checked |
| ✅ | Reflection, method handles, VarHandle, proxies |  |
| ✅ | Helpful NullPointerException messages |  |
| ❔ | Preview features, by `--enable-preview` |  |

## Threads

More: [the JVM](reference/emulated/jvm.md).

| | | |
|---|---|---|
| ✅ | Threads, monitors, wait and notify |  |
| ✅ | Virtual threads |  |
| ✅ | Structured concurrency, scoped values |  |
| ✅ | java.util.concurrent |  |
| ✅ | Interrupts, park, timed waits |  |
| ✅ | Thread dumps, contention times |  |
| ✅ | Waits that end for no reason |  |

## Memory and the collector

| | | |
|---|---|---|
| ✅ | Memory that runs out, deep stacks |  |
| ✅ | Weak, soft and phantom references, finalizers, cleaners |  |
| ✅ | A collection at any moment | [when the script says](guides/failures.md) |
| ⬜ | G1 and ZGC working beside the program | a collection is one step |
| ✅ | Compressed references, object layout, 32 bits |  |

## The JDK's library

Each has at least a program whose output is that of a real JVM.

| | | |
|---|---|---|
| ✅ | Collections, streams, text, time, locales |  |
| ✅ | Files and channels, mapped files, locks |  |
| ✅ | Zip and jar files, zip file systems |  |
| ✅ | Sockets, selectors, asynchronous channels |  |
| ✅ | HTTP client and server |  |
| ✅ | TLS, certificates, ciphers |  |
| ✅ | Logging, JDBC |  |
| ✅ | XML: parsers, XPath, signatures |  |
| ✅ | Serialization |  |
| 🟡 | Management beans | two memory pools; not from another machine |
| ✅ | javac and JShell |  |
| ✅ | Processes and signals | `java` runs as it is; any other program is [played by the script](guides/started-programs.md) |
| 🟡 | Naming (JNDI) | tried only without a server |
| 🟡 | Images | made, read and written as PNG, GIF, BMP; no drawing |
| ⬜ | Preferences |  |
| ✅ | Foreign memory |  |
| ⬜ | Foreign functions, JNI | a script could play the library, as it plays a program |
| ⬜ | Java agents |  |
| ⬜ | Vector API |  |
| ⬜ | Flight Recorder | as on a JVM built without it |
| ⬜ | Swing and AWT windows |  |
| ⬜ | RMI, and management from another machine |  |

## Compilers

When a real JVM compiles a method, and how, changes from run to run. Here a script says it, and that counts as done. More: [compilers](reference/emulated/compiler.md).

| | | |
|---|---|---|
| ✅ | Interpreter |  |
| 🟡 | HotSpot's intrinsics | [digests, sums, ciphers, large numbers, Base64, strings and hash codes](reference/emulated/compiler.md#hotspots-intrinsics); others of its methods run the JDK's Java code |
| ✅ | C1 | two [small differences](reference/emulated/compiler.md#the-quick-compiler-c1) |
| ✅ | C2: loads and stores moved, joined and left out | by numbered choices |
| 🟡 | C2: small methods taken in | not those that make calls or objects of their own |
| 🟡 | C2: objects that don't leave a method | not one kept in another, nor joined with another |
| 🟡 | C2: loops | those that count an `int` up or down |
| 🟡 | C2: `VarHandle` and compare-and-swap | each works, but as a call, which nothing moves past |
| ⬜ | C2: vector instructions |  |

## Files and disks

More: [files](reference/emulated/files.md), [power cuts](guides/power-cuts.md).

| | | |
|---|---|---|
| ✅ | Power cuts: ext4 |  |
| ✅ | Power cuts: btrfs |  |
| 🟡 | Power cuts: APFS | no half-written page |
| ⬜ | Power cuts: NTFS | Windows has Linux's rules so far |
| ⬜ | XFS, ZFS |  |
| 🟡 | Full disk | on Linux |
| 🟡 | Writes seen half done | on Linux |
| ⬜ | Read and write errors |  |
| ⬜ | Network file systems |  |

## The world around

More: [network](reference/emulated/network.md), [time](reference/emulated/time.md).

| | | |
|---|---|---|
| ✅ | Several JVMs on one machine |  |
| ✅ | Several machines |  |
| ✅ | Networks that are cut, slow or lose datagrams |  |
| ✅ | TCP resets, lingering closes, full buffers |  |
| 🟡 | IPv6 | within a machine |
| ✅ | Clocks that are set, or differ between machines |  |
| ✅ | Clocks that run at different speeds | up to a tenth apart, as Linux allows |
| ✅ | Processes that are killed, or played by the script |  |
| 🟡 | Name servers | machines find each other by name; a lookup can't be made to fail |
| ➖ | Programs in machine code, really run | a script plays them, which is what a test needs |

## Finding the order that breaks

A script finds one order. A search that tries many by itself is still to come.

| | | |
|---|---|---|
| ✅ | By a script, step by step |  |
| ✅ | By hand, with a debugger that goes back |  |
| ✅ | Again and again from one point (snapshots) |  |
| ✅ | Every state after a power cut |  |
| ⬜ | At random, with a seed |  |
| ⬜ | PCT: at random, with few changes of thread |  |
| ⬜ | All orders of a few places |  |
| ⬜ | With partial order reduction |  |
| ⬜ | Guided by what was reached |  |

## Using it

| | | |
|---|---|---|
| ✅ | Python |  |
| ✅ | Java |  |
| ✅ | Rust |  |
| ⬜ | JUnit extension |  |
| ⬜ | Install without building |  |
| ⬜ | In the real world, as a JVM for daily use |  |
| ⬜ | Recording a run and going back in it |  |
| ⬜ | Runs larger than memory |  |
| ✅ | Runs on Linux, macOS, Windows |  |
