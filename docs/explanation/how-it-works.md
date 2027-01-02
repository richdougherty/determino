# How it works, and how far to trust it

## The world as data

A `World` is an isolated, self-contained data structure representing simulated machines and the network connecting them. Each machine simulates memory, disks, clocks, and a minimal OS with processes (including JVMs). Nothing inside an isolated world touches real OS threads, files, or sockets. The exception is a machine that you [connect to the real one](../guides/java-command.md), as `determino-java` does: its files, network and clock are your computer's.

Because the entire state is plain data, a world can be copied in a few milliseconds, diffed against another world, or serialized to disk and reloaded later. It is also why nothing from the host gets in: the Java program sees only the simulated environment.

## Explicit scheduling and determinism

The simulator exposes every possible next action—a thread's next memory access, a network packet arriving, a dirty page flushing to disk, a power cut—and only executes the exact step requested by your script, the debugger, or `world.run()`.

`world.run()` simply picks runnable steps in a fixed, arbitrary order. It is a convenience for advancing execution, not an attempt to model realistic hardware timing.

Sources of non-determinism within a JVM, such as identity hash codes, `Set.of` iteration order, and random bytes, are also fixed deterministically and controlled via a `seed`.

## The JVM and layers

Determino interprets JVM bytecode directly from your `.class` files and the JDK's class files. Standard JDK components such as `java.util.concurrent` locks, thread pools, and the HTTP client run as actual JDK bytecode. Only a small set of JDK internals (such as lambda metafactories and string concatenation; see [the JVM reference](../reference/emulated/jvm.md)) are implemented directly, while native methods, monitors, class loading, references, virtual threads, and heap limits are emulated the way HotSpot does them.

Memory consistency is implemented as a separate layer underneath execution, allowing the same bytecode to run with sequential consistency or under x86, ARM, or POWER memory rules. Simulated compiler optimizations (moving loads and stores) sit as a third layer on top.

## Why it doesn't search automatically

Determino is a deterministic execution engine, not an automated schedule explorer. That makes it well suited to reproducing known or suspected bugs and writing targeted regression tests, rather than answering "is there any schedule that breaks this code?".

Keep two caveats in mind when interpreting results:

- **A bug triggered in determino** is valid according to our models of the JVM, CPU, and OS. Because those models can have bugs or simplifications, you should still confirm the issue on a real machine.
- **A passing run** tells you only that the one schedule your script executed passed. It says nothing about other thread interleavings or hardware reorderings.

## Validation against real machines

- **Instruction and JDK test suite:** The test programs in [tests/guests/](../../tests/guests) check hundreds of observable JVM details—including every bytecode instruction—against output recorded from real JDKs.
- **Doug Lea's JSR 166 tests:** We ran all 4,131 tests of the JSR 166 TCK for `java.util.concurrent` once each in a fixed schedule. On JDK 21, 4,128 matched a real JVM; two of the remaining three failed due to our fixed scheduling order (since changed), and one is a known bug in how determino links a lambda. Under the `arm` memory model, all 4,131 matched a real JVM.
- **Memory models:** The `arm` memory model was cross-checked against an earlier model (which was itself tested against Arm's official specification) across ~11,000 small litmus programs, matching on all but one [known difference](../reference/emulated/memory.md#not-modelled-or-simpler). The `power` model was checked similarly on a smaller test set. The `x86` model implements standard TSO with per-core store buffers.
- **OS, disks, and networking:** Linux behaviour is modelled from kernel source code and tests on real machines. macOS APFS behaviour is partially inferred because APFS is closed-source; see [the emulation reference](../reference/emulated/README.md) for specifics.

None of this shows full equivalence. If determino allows a behaviour that a real JVM or OS cannot produce, or fails to reproduce one that it can, please [report the discrepancy](../../CONTRIBUTING.md#report-a-difference).
