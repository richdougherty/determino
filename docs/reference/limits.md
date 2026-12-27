# What isn't emulated

What isn't emulated ends the run with `NotModelled` and the name of what was asked for. The program doesn't see an exception, so it can't go on with a wrong answer.

These were tried with JDK 21.0.13 and 25.0.5 for Linux, alike on both.

## The run stops

| What a program wants | Stops at |
|---|---|
| **To start a process**: `ProcessBuilder`, `Runtime.exec` of a program that is on the machine's disk. For one that isn't, Java's `IOException` comes, as it should | `ProcessImpl.forkAndExec` |
| **To measure itself**: how long threads were blocked or waited (`setThreadContentionMonitoringEnabled`), their processor time (`setThreadCpuTimeEnabled`), the highest use of a memory pool | `ThreadImpl`, `MemoryPoolImpl` |
| **To record itself**: Java Flight Recorder | `jdk.jfr.internal.JVM` |
| `WatchService` on Windows | `WindowsNativeDispatcher` |
| A file's own attributes on Linux and macOS (`UserDefinedFileAttributeView`) | `UnixNativeDispatcher.fsetxattr0` and the like |
| Multicast groups; `InetAddress.isReachable` | `Net.joinOrDrop4`; `isReachable0` |

## It ends otherwise than on a real JVM

- **Libraries with native code** (JNI) can't be loaded: `UnsatisfiedLinkError`. So `java.awt` doesn't work, headless either.
- **Native code by `java.lang.foreign`** can't be called: `Linker.nativeLinker()` throws `UnsupportedOperationException`, as on a real JVM for a processor that the JDK has no linker for.
- **No class is verified.** A class file that a real JVM refuses may run.
- **No IPv6.** A machine has IPv4 addresses alone. A socket to or on another throws `SocketException`, as on a real machine whose kernel has none.
- The memory beans tell of two pools, `Heap` and `Metaspace` (always 0), where HotSpot with G1 has eight, and of no collectors.
- `HotSpotDiagnosticMXBean.getVMOption` knows six options: `CompactStrings`, `MaxDirectMemorySize`, `MaxHeapSize`, `ObjectAlignmentInBytes`, `UseCompressedClassPointers` and `UseCompressedOops` (the last three not on 32 bits). Of any other it says, as HotSpot does of a wrong name, that it doesn't exist.
- A collection does all of its work in one step.
- On [32 bits](emulated/jvm.md#32-bits), `-XX:+AlwaysAtomicAccesses` isn't read, and a program's objects can take more than 2 to 4 GB.
  Mapped files have the addresses from 2 GB to 3.75 GB, and none is given twice.
- 32-bit Windows is not there.
- On Windows `UserDefinedFileAttributeView` is given, and a write with it throws `FileSystemException`.
- On Windows, a write through a mapping doesn't change the file's time.

## What a script can't bring about

- On macOS and Windows, a read that sees half of what one call writes to a file. On [Linux](emulated/files.md#in-the-middle-of-a-write) it can.
- A page that is half written at a power cut, and a full disk on macOS or Windows.
- On JDK 25 and ARM or POWER, a `notify` that is lost to an interrupt of the same moment. By the source it seems possible there; it was seen only on 21, where the step `overlook` does it.
- A volatile `long` in two pieces, as some 32-bit ARM processors could give it: here it is always one.
- All that a compiler may do. HotSpot's C1 and C2 are there only where the script asks for them, and C2 only with [these choices](emulated/compiler.md).
- An older processor's or another vendor's memory than [the ones there are](emulated/memory.md): no RISC-V or s390x.

## Libraries that were tried

Sixty known Java libraries, each with a small program, run with 0.7.1 and compared with a real JVM on Linux:

| | Same output | Stopped by name | Another output |
|---|---|---|---|
| JDK 21 | 60 | 0 | 0 |
| JDK 25 | 60 | 0 | 0 |

- Among those that go: Spring, Guava, Caffeine, Netty, Jackson, Reactor, RxJava, JUnit, Mockito, Tomcat, Undertow, gRPC, Derby, H2, Quartz, Pekko, Lucene and JGit. A small program says little about all of a library.

## Speed

Some ten million steps (bytecodes and system calls) a second on a server's core of 2.1 GHz, and fewer with `x86` or `arm` memory. HotSpot's interpreter is some fifty times faster. The programs above take 1 to 100 seconds here, and 0.1 to 1.7 on a real JVM.
