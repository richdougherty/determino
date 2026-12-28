# What works, and what is still to do

<!-- Written by scripts/what_works.py from features.toml. -->

**Done** means that a Java program can be led through what it could meet there, and that programs which use it gave what a real JVM gives, or what the documents say. If a script has to play the other side, that counts. It doesn't mean that no fault is left. What isn't there stops the run by its name, or is told under [what isn't emulated](reference/limits.md).

| | ✅ done | 🟡 in part | ⬜ not started | ❔ not tried | ➖ out of scope |
|---|---|---|---|---|---|
| [Java versions](#java-versions) | 2 |  | 4 |  |  |
| [Processors and memory models](#processors-and-memory-models) | 6 | 1 | 3 |  |  |
| [Operating systems](#operating-systems) | 1 | 2 | 1 |  |  |
| [Libraries and applications](software.md) | 126 |  |  |  |  |
| [JVMs](#jvms) | 1 | 1 | 3 |  |  |
| [The language and its class files](#the-language-and-its-class-files) | 8 | 1 |  | 1 |  |
| [Threads](#threads) | 7 |  |  |  |  |
| [Memory and the collector](#memory-and-the-collector) | 4 |  | 1 |  |  |
| [The JDK's library](#the-jdks-library) | 12 | 4 | 6 |  |  |
| [Compilers](#compilers) | 3 | 5 | 3 |  |  |
| [Files and disks](#files-and-disks) | 2 | 3 | 4 |  |  |
| [The world around](#the-world-around) | 7 | 2 |  |  | 1 |
| [Steering a run](#steering-a-run) | 9 | 1 | 1 |  |  |
| [Searching by itself](#searching-by-itself) | 1 |  | 6 |  |  |
| [Debuggers](#debuggers) | 5 | 3 | 1 |  |  |
| [Installing and starting it](#installing-and-starting-it) | 7 | 1 | 5 |  |  |

## What comes next

In this order, as planned today.

- [x] OpenJ9 as a second JVM (0.9)
- [x] Faster runs, a fast start, and a profiler that counts steps (0.11)
- [x] Stacks as deep as a real JVM's (0.12)
- [x] Java's access modes as a memory model (JAM) (0.13)
- [x] Java agents: `-javaagent`, and classes that change while they run (0.14)
- [x] Java's debugging protocol, and `determino-jdb` (0.15)
- [x] One field as each thread sees it, and commands to bring stores to memory (0.16)
- [x] Back in time, from a script: by a line, or to the last write of a field (0.17)
- [x] VS Code, by the Debug Adapter Protocol (0.18)
- [x] VS Code's buttons to step back, and memory as each thread has it beside the locals (0.19)
- [x] A debugger on one screen (TUI) (0.20)
- [x] Debugging sessions to save and to share (0.21)
- [x] Limits of memory like a real JVM's (0.22)
- [x] Commands of the debugger for the disk, the clock, the network and the power (0.23)
- [x] `determino-java`, with the words of the `java` command (0.25)
- [x] Programs that are modules (0.26)
- [x] Programs in the real world, with this computer's files, network and clock (0.27)
- [x] Recording a run in the real world, and going back over it (0.28)
- [ ] Packages: PyPI, Maven Central, crates.io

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
| 🟡 | Java access modes (JAM) | plain, opaque, acquire and release, volatile; no load buffering |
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
| ✅ | Modules |  |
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
| 🟡 | Java agents | `-javaagent`, attaching and new versions of classes, so Mockito 5 and JaCoCo run; transformers aren't told of the JDK's own classes as they load. [More](reference/emulated/jvm.md#java-agents) |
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
| ⬜ | OpenJ9's compiler | its methods run as its interpreter has them |
| ⬜ | GraalVM's compiler |  |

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

## Steering a run

What a script, or somebody at the [debugger](guides/debugger.md), can do. More: [tests](guides/tests.md), [points and steps](reference/points-and-steps.md).

| | | |
|---|---|---|
| ✅ | Step by step, to a line, to a condition |  |
| ✅ | Hold a thread, let it go, choose who is next |  |
| ✅ | Choose what happens next: a store that arrives, a packet, the disk |  |
| ✅ | Look at threads, locals, objects, memory, locks, disks |  |
| ✅ | Play the world outside: input, other programs, clocks, networks |  |
| ✅ | Keep a world and come back to it, in memory or in a file |  |
| ✅ | Go back | by the debugger's `back`, a command at a time |
| 🟡 | By chance | a script can draw its choices from a seeded generator of its own; nothing is ready made |
| ✅ | One place in memory as each thread sees it | `views`, for all models alike. [How](guides/debugger.md#one-field-as-each-thread-has-it) |
| ✅ | Back in time: by a line, by a step, or to the last write of a field | [how](guides/debugger.md#back-in-time) |
| ⬜ | Runs larger than memory |  |

## Searching by itself

A script finds one order. These would look for it. None says that there is no other.

| | | |
|---|---|---|
| ✅ | Every state after a power cut | a script goes through them |
| ⬜ | At random, with a seed |  |
| ⬜ | PCT: at random, with few changes of thread |  |
| ⬜ | All orders of a few places |  |
| ⬜ | With partial order reduction |  |
| ⬜ | Guided by what was reached |  |
| ⬜ | A hostile mode: collections, wake-ups and stores at the worst moment |  |

## Debuggers

One protocol for all of them is the plan, so that each can do what the others can.

| | | |
|---|---|---|
| ✅ | A debugger of its own, for a terminal | [in the manner of jdb and gdb](guides/debugger.md) |
| 🟡 | What was done by hand, as a script | its commands can be kept and run again; not yet as Python or Java |
| 🟡 | Java's wire protocol (JDWP), for debuggers that there are | breakpoints, steps, fields, exceptions, calls. [More](reference/debugging-protocol.md) |
| 🟡 | `determino-jdb`: jdb's commands, and determino's beside them | jdb's own |
| ✅ | Threads, memory and the console on one screen (TUI) | `--screen`. [How](guides/debugger.md#on-one-screen) |
| ✅ | VS Code, and other editors by the Debug Adapter Protocol | breakpoints with conditions, data and exceptions, steps, back in time, and determino's commands in its console. [How](guides/vs-code.md) |
| ⬜ | IntelliJ |  |
| ✅ | A session saved, to share | with all there is to go back over, for the same version. [How](guides/debugger.md#save-a-session) |
| ✅ | Recording a run in the real world | and going back over it. [How](guides/java-command.md#look-at-a-run-afterwards) |

## Installing and starting it

| | | |
|---|---|---|
| ✅ | On Linux, macOS and Windows |  |
| ✅ | From Python |  |
| ✅ | From Java |  |
| ✅ | From Rust |  |
| ✅ | Built from source |  |
| ⬜ | Wheels for Python (PyPI) |  |
| ⬜ | A jar for Java (Maven Central) |  |
| ⬜ | A crate for Rust (crates.io) |  |
| ⬜ | Programs to download, without a compiler |  |
| ✅ | JUnit's own tests, steered by a script | [how](guides/junit.md) |
| ⬜ | JUnit extension |  |
| ✅ | As the `java` command: the same options | `determino-java`. [How](guides/java-command.md) |
| 🟡 | In the real world: this computer's files, network, clock and processes | on Linux and macOS. [How](guides/java-command.md), and [what differs](reference/emulated/real-world.md) |
