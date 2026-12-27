# What isn't emulated

What isn't emulated ends the run with `NotModelled` and the name of what was asked for. The program doesn't see an exception, so it can't go on with a wrong answer.

These were tried with JDK 21.0.13 and 25.0.5 for Linux, alike on both.

## The run stops

| What a program wants | Stops at |
|---|---|
| **To start a program** by `ProcessBuilder` or `Runtime.exec` that is on the machine's disk, but is neither `java` nor [played by the script](emulated/jvm.md#processes-and-signals) | the program's name |
| **To measure itself**: how long threads were blocked or waited (`setThreadContentionMonitoringEnabled`) | `ThreadImpl` |
| **To record itself**: Java Flight Recorder | `jdk.jfr.internal.JVM` |

## It ends otherwise than on a real JVM

- **Libraries with native code** (JNI) can't be loaded: `UnsatisfiedLinkError`. So `java.awt` doesn't work, headless either.
- **Native code by `java.lang.foreign`** can't be called: `Linker.nativeLinker()` throws `UnsupportedOperationException`, as on a real JVM for a processor that the JDK has no linker for.
- **Class files older than Java 6** (before version 50) aren't verified. One that a real JVM refuses may run. The JDK's own classes aren't verified either, here or there.
- A `VerifyError` tells what is wrong and where, but doesn't show the frame and the bytecode.
- **No IPv6.** A machine has IPv4 addresses alone. A socket to or on another throws `SocketException`, as on a real machine whose kernel has none.
- The memory beans tell of two pools, `Heap` and `Metaspace` (always 0), where HotSpot with G1 has eight, and of no collectors.
- `HotSpotDiagnosticMXBean.getVMOption` knows six options: `CompactStrings`, `MaxDirectMemorySize`, `MaxHeapSize`, `ObjectAlignmentInBytes`, `UseCompressedClassPointers` and `UseCompressedOops` (the last three not on 32 bits). Of any other it says, as HotSpot does of a wrong name, that it doesn't exist.
- A collection does all of its work in one step.
- On [32 bits](emulated/jvm.md#32-bits), `-XX:+AlwaysAtomicAccesses` isn't read, and a program's objects can take more than 2 to 4 GB.
  Mapped files have the addresses from 2 GB to 3.75 GB, and none is given twice.
- 32-bit Windows is not there.
- On Windows, a write through a mapping doesn't change the file's time.

## What a script can't bring about

- On macOS and Windows, a read that sees half of what one call writes to a file. On [Linux](emulated/files.md#in-the-middle-of-a-write) it can.
- A full disk on macOS or Windows, and on macOS a page that is half written at a power cut. On [Linux](emulated/files.md#a-page-that-is-half-written) both can be.
- On JDK 25 and ARM or POWER, a `notify` that is lost to an interrupt of the same moment. By the source it seems possible there; it was seen only on 21, where the step `overlook` does it.
- A volatile `long` in two pieces, as some 32-bit ARM processors could give it: here it is always one.
- All that a compiler may do. HotSpot's C1 and C2 are there only where the script asks for them, and C2 only with [these choices](emulated/compiler.md).
- An older processor's or another vendor's memory than [the ones there are](emulated/memory.md): no RISC-V or s390x.
- Between processes, a store to a mapped file that is late: each sees it with the step in which it reaches the storing process's memory, also on ARM and POWER, where a real processor lets another process see it later, or two stores in another order.

## Libraries that were tried

Sixty known Java libraries, each with a small program, run with 0.7.1 and compared with a real JVM on Linux:

| | Same output | Stopped by name | Another output |
|---|---|---|---|
| JDK 21 | 60 | 0 | 0 |
| JDK 25 | 60 | 0 | 0 |

- Among those that go: Spring, Guava, Caffeine, Netty, Jackson, Reactor, RxJava, JUnit, Mockito, Tomcat, Undertow, gRPC, Derby, H2, Quartz, Pekko, Lucene and JGit. A small program says little about all of a library.
- With several machines in one world, a small program each, run once and compared by hand while 0.7.2 was made: ZooKeeper and
  Ratis with three servers, JGroups, Infinispan, Hazelcast and JmDNS with two. Hazelcast's nodes found each other and counted
  right; its shutdown was not waited for. On one machine Kafka, Artemis, MapDB, Vert.x and Jetty.

## Speed

Some ten million steps (bytecodes and system calls) a second on a server's core of 2.1 GHz, and fewer with `x86` or `arm` memory. HotSpot's interpreter is some fifty times faster. The programs above take 1 to 100 seconds here, and 0.1 to 1.7 on a real JVM.
