# Limits of the emulation

When a program requests something that is not emulated, the run stops with `NotModelled` and the name of what was requested. The program does not see an exception, so it cannot continue with a wrong answer.

These items were tested with JDK 21.0.13 and 25.0.5 for Linux, with the same behaviour on both.

## The run stops

| What a program requests | Stops at |
|---|---|
| **Drawing** with `java.awt`: `Graphics2D`, fonts, JPEG, or scaling an image. When headless, a program can create a `BufferedImage`, set and read its pixels, and write it as PNG, GIF or BMP | the native method |
| **Communicating with another JVM** via `sun.tools.attach`, except `load`, and a directory in the `Boot-Class-Path` of a Java agent | what was requested |
| **Starting a program** with `ProcessBuilder` or `Runtime.exec` that is on the machine's disk, but is neither `java` nor [scripted](emulated/jvm.md#processes-and-signals) | the program's name |

## Differences from a real JVM

- **Libraries with native code** (JNI) cannot be loaded and throw `UnsatisfiedLinkError`, unless [a script supplies their methods](../guides/native-libraries.md). The thread's earlier stores are in memory before such a method begins, also on OpenJ9, which has no barrier there.
- **C functions called via `java.lang.foreign`** are [a small part of the C library, and what a script supplies](../guides/native-libraries.md#supply-c-functions-for-javalangforeign). The linker is the JDK's own for processors without a special one: it throws an exception for a union passed by value.
- **No Java Flight Recorder**, just as on a JVM built without it: `FlightRecorder.isAvailable()` returns false, `new Recording()` throws `IllegalStateException`, and the program's own events do nothing.
- **Class files older than Java 6** (before version 50) are verified less strictly: where two paths with different object classes merge, [what the classes have in common](emulated/jvm.md#not-modelled-or-simpler) is not checked. The JDK's own classes are not verified here or on a real JVM.
- A `VerifyError` states what is wrong and where, but does not include the frame or the bytecode.
- **IPv6 is off by default:** Enable it with [`ipv6=True`](emulated/network.md#ipv6). There are no link-local addresses, and IPv6 multicast groups work on Linux only. Without `ipv6=True`, opening or connecting a socket with an IPv6 address throws `SocketException`, as on a real machine without kernel IPv6 support. Most real machines have IPv6 enabled, so some messages and addresses differ there.
- `HotSpotDiagnosticMXBean.getVMOption` recognises about 50 of HotSpot's options: those that a program can set, such as `HeapDumpOnOutOfMemoryError`, those that programs commonly read, such as `MaxHeapSize` and `UseCompressedOops`, and those that choose a collector. For any other option, it reports that the option does not exist, as HotSpot does for an invalid name. A program can set an option with `setVMOption` and read it back, but only `ShowCodeDetailsInExceptionMessages` has an effect. That one can also be given at the start, on both JVMs: `options=["-XX:-ShowCodeDetailsInExceptionMessages"]` leaves out what was `null` from the message of a `NullPointerException`. No heap dump is written. With `jvm="openj9"` no option exists; a Semeru JDK has OpenJ9's words for that.
- Garbage collection completes all of its work in one step.
- On [32 bits](emulated/jvm.md#32-bits), `-XX:+AlwaysAtomicAccesses` is not read.
  Mapped files use the addresses from 2 GB to 3.75 GB, and no address is assigned twice while unused ones are left, unless a script [allows it for off-heap memory](../guides/native-memory.md#show-what-the-program-reads-instead).
- 32-bit Windows is not available.
- On Windows, writing through a mapping does not update the file's timestamp.

## Floating point

determino produces bit-identical results on every host: `+`, `-`, `*`, `/`, `%`, `sqrt`, and `fma` are correctly rounded to IEEE 754, and determino computes all other functions itself. Real JVMs differ from each other in two places, where determino always gives one answer:

- **The lowest bits of `Math.sin`, `cos`, `tan`, `log`, `log10`, `exp`, `pow`**, and on JDK 25 `tanh` and `cbrt`. HotSpot has its own code for these on each processor, whereas determino matches `StrictMath` to the last bit. For random inputs, HotSpot on x86-64 differed on 2% to 11% of inputs by up to 2 ULPs, and OpenJ9 21 matched determino. Printed results may therefore differ in their last digit from a real machine.
- **The bit pattern of a `NaN` result**, which `doubleToRawLongBits` exposes. determino produces [x86-64 `NaN` bits](emulated/jvm.md#behaviour-that-java-does-not-specify) on every emulated processor.

## Behaviour that a script cannot reproduce

- On macOS and Windows, a read that sees half of what a single call writes to a file. This can happen on [Linux](emulated/files.md#in-the-middle-of-a-write).
- A full disk on macOS or Windows, and a half-written page at a power cut on macOS. Both can happen on [Linux](emulated/files.md#a-page-that-is-half-written).
- On JDK 25 and ARM or POWER, a `notify` lost to an interrupt at the same moment. Based on the source code it seems possible there, though it was seen only on JDK 21, where the `overlook` step produces it.
- A volatile `long` in two pieces, as some 32-bit ARM processors could produce; here it is always one piece.
- Everything a compiler may do. HotSpot's C1 and C2 are present only where the script asks for them, and C2 only with [these choices](emulated/compiler.md).
- HotSpot 21's code for looping over multiple blocks of a SHA-2 digest: in HotSpot 21 no collection occurs between two blocks of one `update`, whereas here one can. Its [intrinsics](emulated/compiler.md#hotspots-intrinsics) for one block are present.
- Memory of older processors or other vendors than [the ones available](emulated/memory.md). RISC-V is there for HotSpot only.
- On POWER and 32-bit ARM, two processes that see two stores to a mapped file in opposite orders: a store reaches all threads of all processes [at the same step](emulated/files.md#mapped-files). A load can still read a value from before it.

## Libraries

[Software that runs](../software.md) provides the list and versions. [Supported features and known gaps](../features.md) covers the rest, part by part.

## Speed

On a 2.8 GHz server core, a world runs 10 to 20 million steps (bytecodes and system calls) per second in library code, and up to 50 million in a simple loop. With `x86` or `arm` memory it runs about half as many.

Of 111 test programs, each with a Java library, half finish within 6 seconds and nine in ten within 30 seconds; the longest takes 4 minutes. On a real JVM, half finish within a second. A typical program takes about six times as long as with `java`, including the start of the JVM. One that computes for a long time can take more than a hundred times as long, because a real JVM compiles its loops to machine code.
