# What isn't emulated

What isn't emulated ends the run with `NotModelled` and the name of what was asked for. The program doesn't see an exception, so it can't go on with a wrong answer.

These were tried with JDK 21.0.13 and 25.0.5 for Linux, alike on both.

## The run stops

| What a program wants | Stops at |
|---|---|
| **To draw** with `java.awt`: `Graphics2D`, fonts, JPEG, scaling an image. Headless, a `BufferedImage` can be made, its pixels set and read, and written as PNG, GIF or BMP | the native method |
| **A Java agent**, by `-javaagent` or by attaching to a JVM. Mockito 5 does so. It needs none with two files in `mockito-extensions`: `org.mockito.plugins.MockMaker` with the line `mock-maker-subclass`, and `org.mockito.plugins.MemberAccessor` with `member-accessor-reflection`. Final classes and static methods can't be mocked then | the option, or `Perf.attach0` |
| **To start a program** by `ProcessBuilder` or `Runtime.exec` that is on the machine's disk, but is neither `java` nor [played by the script](emulated/jvm.md#processes-and-signals) | the program's name |

## It ends otherwise than on a real JVM

- **Libraries with native code** (JNI) can't be loaded: `UnsatisfiedLinkError`.
- **Native code by `java.lang.foreign`** can't be called: `Linker.nativeLinker()` throws `UnsupportedOperationException`, as on a real JVM for a processor that the JDK has no linker for.
- **No Java Flight Recorder**, as on a JVM built without it: `FlightRecorder.isAvailable()` is false, `new Recording()` throws `IllegalStateException`, and a program's own events do nothing.
- **Class files older than Java 6** (before version 50) aren't verified. One that a real JVM refuses may run. The JDK's own classes aren't verified either, here or there.
- A `VerifyError` tells what is wrong and where, but doesn't show the frame and the bytecode.
- **IPv6 only if it is asked for**, with [`ipv6=True`](emulated/network.md#ipv6), and then only `::1` and `::`: machines find each other by IPv4. Without it a socket to or on one of its addresses throws `SocketException`, as on a real machine whose kernel has none. Most real machines have IPv6, and some texts and addresses differ there.
- **A missing class of an array's elements**: the message of `NoClassDefFoundError` names that class, where HotSpot names the array.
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
- HotSpot 21's code for the loop over several blocks of a SHA-2 digest: with it no collection comes between two blocks of one `update`, and here one can. Its [intrinsics](emulated/compiler.md#hotspots-intrinsics) for one block are there.
- An older processor's or another vendor's memory than [the ones there are](emulated/memory.md): no RISC-V or s390x.
- Between processes, a store to a mapped file that is late: each sees it with the step in which it reaches the storing process's memory, also on ARM and POWER, where a real processor lets another process see it later, or two stores in another order.

## Libraries

[Software that runs](../software.md) has the list, with versions. [What works, and what is still to do](../features.md) goes through the rest, part by part.

## Speed

Some ten million steps (bytecodes and system calls) a second on a server's core of 2.1 GHz, and fewer with `x86` or `arm` memory. HotSpot's interpreter is some fifty times faster. The programs above take 1 to 100 seconds here, and 0.1 to 1.7 on a real JVM.
