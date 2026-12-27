# OpenJ9

With `jvm="openj9"` in `world.java(...)` (Java `.jvm("openj9")`, the debugger `--jvm openj9`, the Rust
program `jvm:openj9`) the machine's JVM is
OpenJ9, the one in IBM Semeru. Without it the JVM is HotSpot. One world can hold machines of both kinds; all JVMs of one
machine are of the same kind. Needs JDK 21 or 25 for Linux on 64 bits; anything else is refused.

The classes are those of the JDK you give, HotSpot's, and beneath them the machine does what OpenJ9 does. What is here
was compared with Semeru 21.0.13 and 25.0.5 (OpenJ9 0.63).

## What it does its own way

| | OpenJ9 | HotSpot |
|---|---|---|
| Whoever leaves a monitor | wakes one waiting thread, and any thread may have it first | the same on 21 |
| Virtual threads on 25 | wait for a monitor and on it apart from the platform threads. A `notify` is for the newest of them that isn't interrupted, and for a platform thread only if there is none. When a monitor is free, all virtual threads that wait for it are told, and any may have it | the one that has waited longest is next, of either kind |
| `wait` | ends by a notice, an interrupt or its time | can also end by a wake that was meant for something else |
| References and finalizers | one thread, "Finalizer thread": all references first, then one finalizer. While a finalizer waits, no reference gets into its queue and no `Cleaner` acts | two threads, that don't hold each other up |
| `ReferenceQueue` | gives the oldest first | gives the newest first |
| `ReferenceQueue.remove()` | can give `null` when two threads wait: the quirk [`openj9-remove-null`](quirks.md), on by default | waits until there is one |
| Exceptions' messages | "divide by zero", "Array index out of range: 3", "A incompatible with B", none for a monitor that isn't held | |
| An initializer that failed | later errors have the first error as their cause | they have a new one that tells of it |
| Stack traces | all frames | at most 1,024 |
| Hash codes | can be below 0 | never are |
| Methods and constructors by reflection | in the class file's order | in another |
| Thread ids | `main` is 2, the next is 24 | `main` is 1 |
| `java.vm.name` and others | Eclipse OpenJ9 VM | |

## What isn't there

- OpenJ9's compiler isn't modelled: the program runs as in the interpreter, and code can't be compiled by hand.
- macOS, Windows, 32 bits.
- Where OpenJ9 has Java classes of its own in place of the JDK's, a program sees HotSpot's. Line numbers in stack traces
  can differ, and the messages for a library that isn't found.
- The messages of errors in class files and in linking (`VerifyError`, `ClassFormatError`, `NoSuchMethodError`,
  `IllegalAccessError`) are HotSpot's.
- OpenJ9's own threads other than the Finalizer thread, and what its management beans say.
- The age at which it lets go of a soft reference, and the files that it writes at an `OutOfMemoryError`.
