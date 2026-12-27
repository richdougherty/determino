# What isn't emulated

What isn't emulated ends the run with `NotModelled` and the name of what was asked for. The program doesn't see an exception, so it can't go on with a wrong answer.

These were tried with JDK 21.0.13 and 25.0.5 for Linux, alike on both.

## The run stops

| What a program wants | Stops at |
|---|---|
| **To start a process**: `ProcessBuilder`, `Runtime.exec` of a program that is on the machine's disk. For one that isn't, Java's `IOException` comes, as it should | `ProcessImpl.forkAndExec` |
| **To watch itself**: thread dumps, `findDeadlockedThreads`, the highest count of threads, processor time, load average, the count of open files | `ThreadImpl`, `OperatingSystemImpl` and others |
| **To record itself**: Java Flight Recorder | `jdk.jfr.internal.JVM` |
| `WatchService` | `LinuxWatchService.inotifyInit` |
| Multicast groups; `InetAddress.isReachable` | `Net.joinOrDrop4`; `isReachable0` |

## It ends otherwise than on a real JVM

- **Libraries with native code** (JNI) can't be loaded: `UnsatisfiedLinkError`. So `java.awt` doesn't work, headless either.
- **Native code by `java.lang.foreign`** can't be called: `Linker.nativeLinker()` throws `UnsupportedOperationException`, as on a real JVM for a processor that the JDK has no linker for.
- **No class is verified.** A class file that a real JVM refuses may run.
- **No IPv6.** A machine has IPv4 addresses alone. A socket to or on another throws `SocketException`, as on a real machine whose kernel has none.
- The memory beans tell of two pools, `Heap` and `Metaspace` (always 0), where HotSpot with G1 has eight, and of no collectors.
- `HotSpotDiagnosticMXBean.getVMOption` knows six options: `CompactStrings`, `MaxDirectMemorySize`, `MaxHeapSize`, `ObjectAlignmentInBytes`, `UseCompressedClassPointers` and `UseCompressedOops` (the last three not on 32 bits). Of any other it says, as HotSpot does of a wrong name, that it doesn't exist.
- A collection does all of its work in one step.
- On [32 bits](emulated/jvm.md#32-bits), `-XX:+AlwaysAtomicAccesses` isn't read, and a process's address space has no
  limit of 2 to 4 GB.
- 32-bit Windows is not there.
- On Windows, a write through a mapping doesn't change the file's time.

## What a script can't bring about

- A read that sees half of what one system call writes: each call is one step.
- A full disk, and a page that is half written at a power cut.
- A plain end of the connection for a client that a closing listener never accepted. On Linux a listener's close is two steps, and one who connects between them can see the end before the reset; here it is one step, and only the reset comes.
- On JDK 21, a `notify` that is lost to an interrupt of the same moment, as a real one was seen to do. Here it always goes on to another thread.
- A volatile `long` in two pieces, as some 32-bit ARM processors could give it: here it is always one.
- All that a compiler may do. Only HotSpot's C2 is there, not C1, only where the script asks for it, and only [these choices](emulated/compiler.md).
- An older processor's or another vendor's memory than [the ones there are](emulated/memory.md): no RISC-V or s390x.

## Libraries that were tried

Sixty known Java libraries, each with a small program, compared with a real JVM on Linux:

| | Same output | Stopped by name | Another output |
|---|---|---|---|
| JDK 21 | 60 | 0 | 0 |
| JDK 25 | 60 | 0 | 0 |

- Among those that go: Spring, Guava, Caffeine, Netty, Jackson, Reactor, RxJava, JUnit, Mockito, Tomcat, Undertow, gRPC, Derby, H2, Quartz, Pekko, Lucene and JGit. A small program says little about all of a library.
- Lucene, JGit and Micrometer were run with 0.7.1, the others with 0.7.0.

## Speed

Some ten million steps (bytecodes and system calls) a second on a server's core of 2.1 GHz, and fewer with `x86` or `arm` memory. HotSpot's interpreter is some fifty times faster. The programs above take 1 to 100 seconds here, and 0.1 to 1.7 on a real JVM.
