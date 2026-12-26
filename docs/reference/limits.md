# What isn't emulated

What isn't emulated ends the run with `NotModelled` and the name of what was asked for. The program doesn't see an exception, so it can't go on with a wrong answer.

These were tried with JDK 21.0.13 and 25.0.5 for Linux, alike on both.

## The run stops

| What a program wants | Stops at |
|---|---|
| **To start a process**: `ProcessBuilder`, `Runtime.exec` | `ProcessImpl.forkAndExec` |
| **To watch itself**: a JVM's uptime, thread counts and dumps, `findDeadlockedThreads`, a thread's CPU time, load average, the machine's free memory, VM options | `VMManagementImpl`, `ThreadImpl`, `OperatingSystemImpl`, `Flag` and others |
| **To record itself**: Java Flight Recorder | `jdk.jfr.internal.JVM` |
| Symbolic links | `UnixNativeDispatcher.symlink0` |
| `WatchService` | `LinuxWatchService.inotifyInit` |
| `FileChannel.write` of several buffers at once | `UnixFileDispatcherImpl.writev0` |
| Native code by `java.lang.foreign` | `ForeignLinkerSupport.isSupported0` |
| Multicast groups; `InetAddress.isReachable` | `Net.joinOrDrop4`; `isReachable0` |

## It ends otherwise than on a real JVM

- **Libraries with native code** (JNI) can't be loaded: `UnsatisfiedLinkError`. So `java.awt` doesn't work, headless either.
- **No class is verified.** A class file that a real JVM refuses may run.
- **No IPv6.** A machine has IPv4 addresses alone.
- `getGarbageCollectorMXBeans` is empty.

## What a script can't bring about

- A read that sees half of what one system call writes: each call is one step.
- A full disk, and a page that is half written at a power cut.
- A plain end of the connection for a client that a closing listener never accepted: on Linux it can come before the reset; here only the reset does.
- On JDK 21, a `notify` that is lost to an interrupt of the same moment, as a real one was seen to do. Here it always goes on to another thread.
- All that a compiler may do. Only HotSpot's C2 is there, not C1, only where the script asks for it, and only [these choices](emulated/compiler.md).
- An older processor's or another vendor's memory than [the ones there are](emulated/memory.md): no RISC-V or s390x.

## Libraries that were tried

Sixty known Java libraries, each with a small program, compared with a real JVM on Linux:

| | Same output | Stopped by name | Another output |
|---|---|---|---|
| JDK 21 | 54 | 6 | 0 |
| JDK 25 | 53 | 6 | 1 |

- Among those that go: Spring, Guava, Caffeine, Netty, Jackson, Reactor, RxJava, JUnit, Mockito, Tomcat, Undertow, gRPC, Derby, H2, Quartz and Pekko. A small program says little about all of a library.
- Stopped: Jetty, Micrometer, Ehcache, Lucene, Commons IO's copy with attributes, and JGit, which looks for the program `git`.
- Another output: Hibernate Validator on 25.

## Speed

Some ten million steps (bytecodes and system calls) a second on a server's core of 2.1 GHz, and fewer with `x86` or `arm` memory. HotSpot's interpreter is some fifty times faster. The programs above take 1 to 100 seconds here, and 0.1 to 1.7 on a real JVM.
