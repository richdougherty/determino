# OpenJ9

To run a machine on OpenJ9 (the JVM in IBM Semeru), set `jvm="openj9"` in `world.java(...)` (`.jvm("openj9")` in Java, `--jvm openj9` in the debugger, or `jvm:openj9` in the Rust program). Without this setting, the JVM is HotSpot. One world can hold machines of both kinds; all JVMs in one machine are of the same kind. It requires 64-bit Linux with JDK 21 or 25; anything else is refused.

The machine uses HotSpot's classes from the JDK you provide and models OpenJ9 behaviour underneath them. This implementation was compared with Semeru 21.0.13 and 25.0.5 (OpenJ9 0.63).

## Differences from HotSpot

| | OpenJ9 | HotSpot |
|---|---|---|
| Thread exiting a monitor | Wakes one waiting thread, and any thread may acquire it first. | Same on 21. |
| Virtual threads on 25 | Wait for a monitor and on it separately from platform threads. A `notify` selects the newest virtual thread that is not interrupted, and a platform thread only if there is none. When a monitor is free, all virtual threads waiting for it are woken, and any may acquire it. | The thread that has waited longest goes next, of either kind. |
| `wait` | Ends on a notification, an interrupt, or its timeout. | Can also end on a wakeup meant for something else. |
| References and finalizers | One thread ("Finalizer thread") handles all references first, then one finalizer. While a finalizer waits, no reference enters its queue and no `Cleaner` acts. | Two threads that do not block each other. |
| `ReferenceQueue` | Returns the oldest first. | Returns the newest first. |
| `ReferenceQueue.remove()` | Can return `null` when two threads wait (the [`openj9-remove-null`](quirks.md) quirk, enabled by default). | Waits until there is one. |
| Exception messages | "divide by zero", "Array index out of range: 3", "A incompatible with B", and none for a monitor that is not held. | |
| A failed initializer | Later errors have the first error as their cause. | Later errors have a new error that refers to it. |
| Stack traces | All frames. | At most 1,024 frames. |
| Hash codes | Can be below 0. | Never below 0. |
| Methods and constructors via reflection | In class file order. | In a different order. |
| Thread IDs | `main` is 2; the next is 24. | `main` is 1. |
| `java.vm.name` and others | Eclipse OpenJ9 VM | |

## What is not included

- OpenJ9's compiler is not modelled: the program runs as in the interpreter, and code cannot be compiled manually.
- `arm` and `power` memory: choosing OpenJ9 there is refused. Those memories hold the instructions HotSpot uses for volatile accesses, monitors and fences, and OpenJ9's differ. On `plain`, `x86`, `views` and `jam` it runs; on `x86`, [leaving a monitor](memory.md#x86) is OpenJ9's.
- macOS, Windows, and 32-bit platforms.
- Where OpenJ9 replaces JDK Java classes with its own, a program sees HotSpot's classes. Line numbers in stack traces and messages when a library is not found can differ.
- Error messages for class file and linking errors (`VerifyError`, `ClassFormatError`, `NoSuchMethodError`, `IllegalAccessError`) are HotSpot's.
- OpenJ9's own threads other than the Finalizer thread, and what its management beans report.
- IBM Semeru gives digests and AES to OpenSSL. Here, the JDK's Java code and [HotSpot's intrinsics](compiler.md#hotspots-intrinsics) do that work, with the same results.
- The age at which it releases a soft reference, and the files it writes on an `OutOfMemoryError`.
