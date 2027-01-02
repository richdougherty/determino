# Supported features and known gaps

<!-- Written by scripts/what_works.py from features.toml. -->

**Done** means that a Java program can be driven through what it could encounter there, and that programs using it behaved as on a real JVM or as the documentation says. If a script has to act as the other side, that counts. It does not mean no bugs remain. Anything unimplemented stops execution and names what is missing, or is listed under [what is not emulated](reference/limits.md).

| | ✅ done | 🟡 in part | ⬜ not started | ❔ not tried | ➖ out of scope |
|---|---|---|---|---|---|
| [Java versions](#java-versions) | 2 | 2 | 2 |  |  |
| [Processors and memory models](#processors-and-memory-models) | 7 | 2 | 1 |  |  |
| [Operating systems](#operating-systems) | 1 | 2 | 1 |  |  |
| [Libraries and applications](software.md) | 141 |  |  |  |  |
| [JVMs](#jvms) | 1 | 2 | 2 |  |  |
| [Language and bytecode](#language-and-bytecode) | 10 | 2 |  |  |  |
| [Threads](#threads) | 7 |  |  |  |  |
| [Memory and garbage collection](#memory-and-garbage-collection) | 5 |  | 1 |  |  |
| [JDK standard library](#jdk-standard-library) | 17 | 5 | 2 |  |  |
| [Compilers](#compilers) | 5 | 6 | 1 |  |  |
| [Files and disks](#files-and-disks) | 6 | 2 | 3 |  |  |
| [Network, clocks, and processes](#network-clocks-and-processes) | 10 | 1 |  |  | 1 |
| [Scripting and execution control](#scripting-and-execution-control) | 13 |  | 1 |  |  |
| [Automated schedule exploration](#automated-schedule-exploration) | 27 | 1 | 3 |  |  |
| [Debuggers](#debuggers) | 16 | 2 | 1 |  |  |
| [Installation and startup](#installation-and-startup) | 8 | 1 | 2 |  |  |

## Planned features

In this order, as planned today.

- [x] OpenJ9 as a second JVM (0.9)
- [x] Faster execution, faster startup, and a profiler that counts steps (0.11)
- [x] Stacks as deep as a real JVM's (0.12)
- [x] Java access modes (JAM) as a memory model (0.13)
- [x] Java agents: `-javaagent` and runtime class changes (0.14)
- [x] Java's debugging protocol and `determino-jdb` (0.15)
- [x] Per-thread memory views of a field, and commands to flush stores to memory (0.16)
- [x] Stepping backwards from a script: by line, or to the last write of a field (0.17)
- [x] VS Code integration via the Debug Adapter Protocol (0.18)
- [x] Reverse-stepping buttons in VS Code, and per-thread memory views beside local variables (0.19)
- [x] Full-screen terminal debugger (TUI), removed in 0.122 (0.20)
- [x] Saving and sharing debugging sessions (0.21)
- [x] Memory limits like a real JVM's (0.22)
- [x] Debugger commands for the disk, clock, network, and power (0.23)
- [x] `determino-java`, accepting the same options as `java` (0.25)
- [x] Modular Java programs (0.26)
- [x] Programs using the host's real files, network, and clock (0.27)
- [x] Recording a run with real files, network, and clock, and stepping back through it (0.28)
- [x] Clearer names in the Python and Java libraries, and clearer guides and messages (0.30)
- [ ] Packages: PyPI, Maven Central, crates.io

## Java versions

| | | |
|---|---|---|
| ⬜ | 8 | no `lib/modules`; needs a different startup path |
| ⬜ | 11 | different startup path and additional native methods |
| 🟡 | 17 | for Linux, where 112 programs with libraries print the same as on a real one; memory models and compilers as in 21. [More](reference/emulated/jvm.md#jdk-17) |
| ✅ | 21 |  |
| ✅ | 25 |  |
| 🟡 | 28 (early access) | the build 28-ea+29 on Linux, with value classes in interpreted code. [More](reference/emulated/jvm.md#jdk-28-early-access) |

## Processors and memory models

See [memory](reference/emulated/memory.md).

| | | |
|---|---|---|
| ✅ | Sequential | no reordering |
| ✅ | x86-64 |  |
| ✅ | ARM64 | four variants, by the instructions that HotSpot generates |
| ✅ | ARMv7 | 32-bit |
| ✅ | POWER |  |
| ✅ | s390x | big-endian |
| ✅ | Views | weaker than x86, for quick checks |
| 🟡 | Java access modes (JAM) | plain, opaque, acquire and release, volatile; no load buffering |
| ⬜ | Java's own memory model | all orders permitted by Java on any processor |
| 🟡 | RISC-V | for HotSpot; no vectors, and OpenJ9 stops with an error |

## Operating systems

Each can be emulated from any host OS. See [macOS](reference/emulated/macos.md) and [Windows](reference/emulated/windows.md).

| | | |
|---|---|---|
| ✅ | Linux |  |
| 🟡 | macOS | no partial writes |
| 🟡 | Windows | no partial writes, no access control lists |
| ⬜ | 32-bit Windows |  |

## JVMs

JVM implementations whose behaviour is emulated where Java leaves it open or implementations differ.

| | | |
|---|---|---|
| ✅ | HotSpot (OpenJDK, Temurin, Corretto and others) |  |
| 🟡 | OpenJ9 (Semeru) | monitors, references, messages on Linux, its own class library with a Semeru JDK 17, 21 or 25, and its compiler in part. See [OpenJ9](reference/emulated/openj9.md) |
| ⬜ | GraalVM's compiler |  |
| ⬜ | Native Image |  |
| 🟡 | Android | Android 17's runtime and class library from a system image, its compiler in part, on x86-64 and 64-bit ARM; no native libraries of a program. See [Android](reference/emulated/android.md) |

## Language and bytecode

| | | |
|---|---|---|
| ✅ | All bytecodes |  |
| ✅ | Bytecode verifier | `VerifyError` messages are shorter |
| ✅ | Lambdas, method references, string concatenation |  |
| ✅ | Records, sealed classes, enums |  |
| ✅ | Pattern matching in switch and instanceof |  |
| ✅ | Modules |  |
| ✅ | Custom class loaders |  |
| ✅ | Reflection, method handles, VarHandle, proxies |  |
| ✅ | Helpful NullPointerException messages |  |
| ✅ | Cross-platform deterministic floating point | every operation produces bit-identical results wherever determino runs |
| 🟡 | Floating point that matches the emulated processor | basic arithmetic is exact; the lowest bits of `Math.sin`, `exp`, `pow` and similar, and `NaN` bit patterns, [can differ](reference/limits.md#floating-point) |
| 🟡 | Preview features (`--enable-preview`) | compared with a real JVM: on JDK 21, string templates, unnamed variables, structured concurrency, and scoped values; on JDK 25, structured concurrency, stable values, primitive types in patterns; on JDK 28, value classes in interpreted code |

## Threads

See [the JVM](reference/emulated/jvm.md).

| | | |
|---|---|---|
| ✅ | Threads, monitors, wait and notify |  |
| ✅ | Virtual threads |  |
| ✅ | Structured concurrency, scoped values |  |
| ✅ | java.util.concurrent |  |
| ✅ | Interrupts, park, timed waits |  |
| ✅ | Thread dumps, contention times |  |
| ✅ | Spurious wake-ups |  |

## Memory and garbage collection

| | | |
|---|---|---|
| ✅ | Out-of-memory errors and deep stacks |  |
| ✅ | Weak, soft and phantom references, finalizers, cleaners |  |
| ✅ | Garbage collection at arbitrary points | [triggered by the script](guides/failures.md) |
| ✅ | Class loaders are collected, and what keeps an object | [find a class loader leak](guides/failures.md#find-what-keeps-a-class-loader) |
| ⬜ | Concurrent G1 and ZGC | collections currently run in one step |
| ✅ | Compressed references, object layout, 32-bit mode |  |

## JDK standard library

Each has at least one program whose output matches a real JVM.

| | | |
|---|---|---|
| ✅ | Collections, streams, text, time, locales |  |
| ✅ | Files and channels, mapped files, locks |  |
| ✅ | ZIP and JAR files, ZIP file systems |  |
| ✅ | Sockets, selectors, asynchronous channels |  |
| ✅ | HTTP client and server |  |
| ✅ | TLS, certificates, ciphers |  |
| ✅ | Logging, JDBC |  |
| ✅ | XML: parsers, XPath, signatures |  |
| ✅ | Serialization |  |
| ✅ | Management beans |  |
| ✅ | javac and JShell |  |
| ✅ | Terminals: raw mode, `stty`, the window's size | [on Linux](reference/emulated/files.md#a-terminal) |
| ✅ | Processes and signals | `java` and the JDK's tools (`javac`, `jar`, ...) run normally; other programs run as [scripted programs](guides/started-programs.md) |
| 🟡 | Naming (JNDI) | tried only without a server |
| 🟡 | Images | create, read, and write PNG, GIF, and BMP; no drawing |
| 🟡 | Preferences | Linux only |
| ✅ | Foreign memory |  |
| 🟡 | JNI libraries | a script supplies the native methods, in Python or Java; loading any other gives an `UnsatisfiedLinkError` |
| 🟡 | Foreign functions | some functions of the C library; a script supplies the others, in Python or Java |
| ✅ | Java agents | `-javaagent`, attach, and new versions of the program's and the JDK's classes; Mockito 5 and JaCoCo run. [More](reference/emulated/jvm.md#java-agents) |
| ✅ | Vector API | runs lane by lane, as in HotSpot's interpreter. [More](reference/emulated/jvm.md#the-vector-api) |
| ⬜ | Flight Recorder | behaves like a JVM built without it |
| ⬜ | Swing and AWT windows |  |
| ✅ | RMI and remote management |  |

## Compilers

On a real JVM, when and how a method is compiled varies across runs. Here the script controls compilation, which counts as done. See [compilers](reference/emulated/compiler.md).

| | | |
|---|---|---|
| ✅ | Interpreter |  |
| 🟡 | HotSpot intrinsics | [digests, sums, ciphers, large numbers, Base64, strings, hash codes, and comparing arrays](reference/emulated/compiler.md#hotspots-intrinsics); other methods run the JDK's Java code |
| ✅ | C1 | two [small differences](reference/emulated/compiler.md#the-quick-compiler-c1) |
| ✅ | C2: reordered, merged, and eliminated loads and stores | controlled by numbered choices |
| ✅ | C2: inlining methods | a script chooses whether methods that still make calls or allocate objects are inlined |
| 🟡 | C2: non-escaping objects | not if stored in another object or merged with another |
| 🟡 | C2: loops | loops counting an `int` up or down |
| ✅ | C2: `VarHandle`, atomic classes, and compare-and-set | all but a few [rare access modes](reference/emulated/compiler.md#not-modelled-or-simpler) |
| 🟡 | C2: vector instructions | loads and stores of one array in counted loops; the elements of an instruction can go in any order |
| 🟡 | OpenJ9's intrinsics | which methods its compiled code has its own code for, by processor; not its vector instructions. See [OpenJ9](reference/emulated/openj9.md#its-intrinsics) |
| 🟡 | OpenJ9's compiler | where it makes loads and stores, loops, monitors and their reservation for one thread, inlined calls, and `VarHandle` accesses; its instructions for ARM and POWER; not its levels. See [OpenJ9](reference/emulated/openj9.md#its-compiler) |
| ⬜ | GraalVM's compiler |  |

## Files and disks

See [files](reference/emulated/files.md) and [power cuts](guides/power-cuts.md).

| | | |
|---|---|---|
| ✅ | Power cuts: ext4 |  |
| ✅ | Power cuts: btrfs |  |
| 🟡 | Power cuts: APFS | no half-written pages |
| ✅ | A bit that flips on the drive | on a disk without file system rules and on ext4. [How](reference/emulated/files.md#a-bit-that-flips-on-the-drive) |
| ⬜ | Power cuts: NTFS | Windows currently uses Linux power-cut rules |
| ⬜ | XFS, ZFS |  |
| ✅ | Full disk |  |
| 🟡 | Partial writes | Linux only |
| ✅ | Every read and write cut short in turn | `world.each_short_io(outcome)`. [How](guides/failures.md#cut-each-read-and-write-short-in-turn) |
| ✅ | Read and write errors | [any error of the system, or fewer bytes than asked for](guides/failures.md#fail-reads-writes-and-other-system-calls) |
| ⬜ | Network file systems |  |

## Network, clocks, and processes

See [network](reference/emulated/network.md) and [time](reference/emulated/time.md).

| | | |
|---|---|---|
| ✅ | Multiple JVMs on one machine |  |
| ✅ | Multiple machines |  |
| ✅ | Network partitions, slow links, and dropped datagrams |  |
| ✅ | Datagrams in another sender's name | from a script |
| ✅ | TCP resets, lingering closes, full buffers |  |
| 🟡 | IPv6 | multicast on Linux only; no link-local addresses |
| ✅ | Clock adjustments and skew between machines |  |
| ✅ | Clock drift | a rate for each machine while time passes |
| ✅ | Stepping from one pending event to the next | timeouts, sleeps, data in transit, and delayed replies, in the order they are due |
| ✅ | Killed processes and scripted processes |  |
| ✅ | Name resolution | machines find each other by name, and a script can give a name [other addresses](reference/emulated/network.md#names) |
| ➖ | Running native executables directly | scripts simulate them instead, which covers testing needs |

## Scripting and execution control

Actions available from a script or the [debugger](guides/debugger.md). See [tests](guides/tests.md) and [points and steps](reference/points-and-steps.md).

| | | |
|---|---|---|
| ✅ | Stepping by step, to a line, or to a condition |  |
| ✅ | Holding, releasing, and scheduling threads |  |
| ✅ | Ordering events: memory stores, network packets, and disk operations |  |
| ✅ | Inspecting threads, locals, objects, memory, locks, and disks |  |
| ✅ | Simulating external state: input, scripted programs, clocks, and networks |  |
| ✅ | Snapshotting and restoring a world in memory or on disk |  |
| ✅ | World files: a program and its machine as JSON | for scripts and the [debugger](reference/world-file.md) |
| ✅ | Stepping back one command | using the debugger's `undo` command |
| ✅ | Reports of a run as JSON: findings, timeline, profile, snapshot | [the fields](reference/reports.md) |
| ✅ | Run policies: thread order, quantum, priorities, late network data | [for a run or a world](guides/run-policy.md) |
| ✅ | Legal but unusual runs: random thread order, late stores and packets, short reads | [chaos](guides/chaos.md), from a seed |
| ✅ | Per-thread memory views | `visibility`, across all memory models. [How](guides/debugger.md#inspect-per-thread-memory-views) |
| ✅ | Reverse stepping: by line, by step, or to the last write of a field | [how](guides/debugger.md#step-backwards-in-time) |
| ⬜ | Runs larger than memory |  |

## Automated schedule exploration

A script drives one schedule. These features would search schedules automatically; none guarantees that other schedules are bug-free.

| | | |
|---|---|---|
| ✅ | Power-cut crash states | a script iterates through them |
| ✅ | Data races of a run | by happens-before, over the accesses that the run made. [How](guides/tests.md#list-the-data-races-of-a-run) |
| ✅ | Calls that only one thread at a time may make | `world.detect_races(exclusive_calls=...)`. [How](guides/tests.md#list-calls-that-only-one-thread-at-a-time-may-make) |
| ✅ | Races that the order of a lock hides | `world.potential_races()`. [How](guides/tests.md#list-races-that-a-lock-hides-by-chance) |
| ✅ | Every load and store of a field, with its value | `world.access_log(field)`, from the history of the world. [How](guides/tests.md#list-every-access-to-a-field) |
| ✅ | Analysis of a long run in parts, with its progress | `world.analyze(...)`. [How](guides/tests.md#show-the-progress-of-a-long-analysis) |
| ✅ | Unpaired calls: what is acquired and not released, or released twice | `world.unpaired_calls(acquire, release)` for two methods that you name. [How](guides/tests.md#find-calls-that-are-not-paired) |
| ✅ | Unsynced output: what a thread sends or prints while its last change of a file is not durable | `world.unsynced_outputs()`; within one thread, not across threads. [How](guides/power-cuts.md#find-output-that-comes-too-early) |
| ✅ | Missed notifications: threads that wait for a `notify` or `signal` that came before | in the text of a run that ends so, and `world.missed_notifications()`; not for waits with a time limit. [How](guides/tests.md#find-missed-notifications) |
| ✅ | Lock order inversions: threads that acquire the same locks in different orders | `world.lock_order_inversions()`, from the history of the world, for monitors, `ReentrantLock`, and write locks; not for read locks or `StampedLock`. [How](guides/tests.md#find-lock-order-inversions) |
| ✅ | Files, sockets, and selectors that a program can no longer close | `world.leaked_files()`, from the history of the world, each with the stack that opened it. [How](guides/tests.md#find-files-and-connections-that-are-never-closed) |
| ✅ | Loads that returned an older value, and the store that each missed | `world.stale_loads()`, from the history of the world. [How](guides/memory-order.md#find-the-loads-that-were-stale) |
| ✅ | Updates that can be lost between a read and a write | `world.lost_updates()`. [How](guides/tests.md#list-the-updates-that-can-be-lost) |
| ✅ | What orders two accesses, so that they are no race | `world.happens_before(access, access)`. [How](guides/tests.md#find-out-what-orders-two-accesses) |
| ✅ | What a race or a lost update does in its other orders | `world.try_race(race, outcome)`. [How](guides/tests.md#try-the-other-orders-of-a-race) |
| ✅ | One run for each hit of a point, with an exception thrown there | `world.each_thrown_exception(point, outcome, exception)`. [How](guides/tests.md#throw-an-exception-at-each-hit-of-a-point) |
| ✅ | One run for each call of a method, with that call skipped or repeated | `world.each_skipped_call(method, outcome)`, `world.each_repeated_call(method, outcome)`. [How](guides/tests.md#skip-or-repeat-each-call-of-a-method) |
| ✅ | One run for each wait, which then ends for no reason | `world.each_spurious_wakeup(outcome)`. [How](guides/tests.md#wake-each-waiting-thread-for-no-reason) |
| ✅ | One run for each read of the wall clock, with the clock shifted there | `world.each_clock_shift(seconds, outcome)`. [How](guides/failures.md#shift-the-clock-at-each-read-in-turn) |
| ✅ | One run for each hit of a point, with that thread delayed | `world.each_delayed_hit(point, outcome)`. [How](guides/tests.md#delay-each-hit-of-a-point) |
| ✅ | Every hit of a point, with values | `world.trace(point)`. [How](guides/tests.md#list-every-hit-of-a-point) |
| ✅ | One run for each lost reply of a server | `server.each_dropped_reply()`. [How](guides/played-server.md#drop-each-reply-in-turn) |
| ✅ | The script as the client of a server | `world.connect_client(port)`. [How](guides/played-server.md#play-the-client-of-a-server) |
| ✅ | Every sequence of some messages to a server | `client.each_exchange(messages, depth)`. [How](guides/played-server.md#try-every-sequence-of-some-messages) |
| ✅ | One run for each place where a request can be split | `socket.each_split()`. [How](guides/played-server.md#split-a-request-at-every-byte) |
| ✅ | Seeded random scheduling | one run for each seed, [alone](guides/run-policy.md) or with [other legal but unusual behaviour](guides/chaos.md) |
| ✅ | PCT: random thread priorities with random drops | one run for each seed, `Policy(threads="random-priority")`. [How](guides/run-policy.md#give-threads-random-priorities) |
| ⬜ | Exploring thread orders at selected points |  |
| ⬜ | Partial-order reduction |  |
| ⬜ | Coverage-guided search |  |
| 🟡 | Adversarial mode: collections, wake-ups, and stores at the worst points | [at random points](guides/chaos.md) |

## Debuggers

A single protocol is planned, so that every debugger supports the same features.

| | | |
|---|---|---|
| ✅ | Built-in terminal debugger | [similar to jdb and gdb](guides/debugger.md) |
| ✅ | Exporting interactive sessions as tests | [in Python or Java](guides/debugger.md#turn-a-session-into-a-test), with `export-test FILE` |
| ✅ | Exporting a thread order to a real JVM | with breakpoints (JDI), or as a JUnit test with latches; `determino.Schedule`, in Python. [How](guides/export-schedule.md) |
| 🟡 | Java Debug Wire Protocol (JDWP) | breakpoints, stepping, fields, exceptions, and calls. [More](reference/debugging-protocol.md) |
| 🟡 | `determino-jdb`: jdb and determino commands | jdb commands only |
| ✅ | Saying why a run stops: deadlock, end, time, or a wait that nothing ends | `stop-reason`, `World.rest()`, and `World.waits()`. [How](guides/debugger.md#see-why-a-run-stops) |
| ✅ | Seeing what a move changed, who stored a value, and where an object was made | `changes`, `last-write`, `allocation-site`, and `tag`. `World.changes_since()`, `World.last_writer()`, and `World.allocation_site()`. [How](guides/debugger.md#see-what-changed-and-who-changed-it) |
| ✅ | Breakpoints on a field's writes and on thrown exceptions | `watch` and `catch`. [How](guides/debugger.md#set-breakpoints) |
| ✅ | Hold each thread that reaches a point while the others go on | `world.run(hold_at=...)`. [How](guides/tests.md#hold-each-thread-at-a-point) |
| ✅ | Breakpoints on a thread blocking, and on a field's value changing | `break blocked` and `watch changes` |
| ✅ | Java expressions in watches, breakpoint conditions, and scripts | compiled by the Eclipse compiler for Java, a separate download. Only `super.method()` is not supported. [How](guides/debugger.md#evaluate-a-java-expression) |
| ✅ | Listing and doing faults: network, system calls, threads, processes, machines | `faults`, `partition`, and `heal`. `World.faults()`. [How](guides/debugger.md#inject-faults) |
| ✅ | A documented protocol, and a program kept for one client after another | `--serve`. [The requests](reference/debug-protocol.md) |
| ✅ | Faults that take time: latency of a link, slow disk, slow system calls such as name lookups |  |
| ✅ | Bandwidth of a link or a disk | `world.set_bandwidth(...)` and `machine.limit_disk_bandwidth(...)`. [Links](reference/emulated/network.md#delivery) and [disks](reference/emulated/files.md#time-on-the-disk) |
| ✅ | VS Code and Debug Adapter Protocol editors | conditional, data, and exception breakpoints, stepping, reverse stepping, determino commands in the console. [How](guides/vs-code.md) |
| ⬜ | IntelliJ |  |
| ✅ | Saving and sharing sessions | with the full history for stepping back, and with bookmarks. The other computer needs the same version of determino. [How](guides/debugger.md#save-and-replay-a-session) |
| ✅ | Recording runs with real files, network, and clock | includes stepping back through the run. [How](guides/java-command.md#save-a-run-to-inspect-afterwards) |

## Installation and startup

| | | |
|---|---|---|
| ✅ | Linux, macOS, and Windows |  |
| ✅ | Python API |  |
| ✅ | Java API |  |
| ✅ | Rust API |  |
| ✅ | Building from source |  |
| ✅ | Prebuilt packages: Python wheels, a Java JAR, and a JavaScript library | for Linux and macOS on x86-64 and ARM, and Windows on x86-64, on the [releases page](https://github.com/richdougherty/determino/releases) |
| ⬜ | Packages in registries: PyPI, Maven Central, and crates.io |  |
| ✅ | Running JUnit tests under script control | [how](guides/junit.md) |
| ⬜ | JUnit extension |  |
| ✅ | `determino-java` | takes a class, JAR file, module, or source file, and the [common JVM options](reference/emulated/jvm.md#options). [How](guides/java-command.md) |
| 🟡 | Host passthrough: the host's files, network, clock, and processes | Linux and macOS only. [How](guides/java-command.md) and [what differs](reference/emulated/host-passthrough.md) |
