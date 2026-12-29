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

## On `arm` and `power` memory

On these memories the code for a volatile access, a fence, a compare-and-swap or a monitor differs from JVM to JVM. A machine on OpenJ9 gets OpenJ9's instructions, never HotSpot's. `arm` and `power` have what OpenJ9's compiler emits. `arm-interpreted` and `power-interpreted` have what its interpreter does. A method runs with the interpreter's instructions until it is compiled, on the `-mixed` memories (`arm-mixed`, `power-mixed`), where each thread has the instructions of what runs its method. The JDK version makes no difference.

The compiler's rows were read in OpenJ9 0.63.1's sources and seen in the code it emits. The interpreter's rows were read in the sources only.

On `arm` (64-bit):

| Access | Compiled code | Interpreter |
|---|---|---|
| Volatile or acquire load | `ldr`, `dmb ishld` | Same. |
| Volatile store | `dmb ishst`, `str`, `dmb ish` | Same. |
| Release store, `lazySet` | `dmb ishst`, `str` | As a volatile store. |
| `fullFence` | `dmb ish` | Same. |
| `acquireFence`, `loadLoadFence` | `dmb ishld` | Same. |
| `releaseFence`, `storeStoreFence` | `dmb ish` | `dmb ishst` |
| End of a constructor with a final field | `dmb ishst` | Same (assumed). |
| Compare-and-swap, every mode | `casal` | `dmb ishst`, `casal`, `dmb ish` |
| Compare-and-swap on `arm-8.0` | `ldxr`, `stlxr` in a loop, then `dmb ish`. A mismatch leaves the loop before the store and the barrier. | `dmb ishst`, the loop, `dmb ish`, always. |
| Monitor enter | A full barrier. | Same. |
| Monitor exit | `stlr` | `dmb ishst`, `str` |

On `power` (POWER8 and later):

| Access | Compiled code | Interpreter |
|---|---|---|
| Volatile or acquire load | Load, `isync`. No branch stands between them, so the `isync` orders nothing in the processor's model. | Same. |
| Volatile store | `lwsync`, store, `sync` | Same. |
| Release store, `lazySet` | `lwsync`, store | As a volatile store. |
| `fullFence` | `sync` | Same. |
| `acquireFence`, `loadLoadFence` | `isync`, which orders nothing. | Same. |
| `releaseFence`, `storeStoreFence` | `lwsync` | Same. |
| End of a constructor with a final field | `lwsync` | Same (assumed). |
| Compare-and-swap, every mode | `lwsync`, `lwarx`, `stwcx.` in a loop, then `sync`. A mismatch leaves the loop before the store and the `sync`. | `lwsync`, the loop, `sync`, always. |
| Monitor enter | `lwarx`, `stwcx.`, a branch, `isync` | `sync` before it and `isync` after it (assumed). |
| Monitor exit | `lwsync`, store | Same. |

Some of these rows are weaker than HotSpot's, and the model then has results that it does not have with HotSpot. They follow from the rows and from the processors' published models; no real processor was run for them.

- On `arm`, a volatile store can be seen before an earlier plain load in its thread is done: `dmb ishst` orders stores only.
- On `arm-8.0`, a compare-and-swap that fails in compiled code orders nothing.
- On `power`, a volatile load does not keep later loads behind it, nor does a compare-and-swap that fails in compiled code.

Not built:

- The interpreter treats an opaque access as a volatile one. Here an opaque access is a plain one.
- The barrier after `new`.
- How a monitor that a thread waits on is left. Leaving it is never put off.
- s390x.

- OpenJ9's compiler keeps a method's instructions as they are and in their order: its optimisations are not modelled. A method can be compiled (number 0 only); it then has the compiler's instructions for the processor on a `-mixed` memory, and nothing else changes. Calls of a `VarHandle`, of `Unsafe` and of the atomic classes from a compiled method count as that method's code. A compile from within a loop is refused, and so is C1, which OpenJ9 does not have.
- `armv7` memory: choosing OpenJ9 there is refused. Its instructions for a 32-bit processor were not read.
- macOS, Windows, and 32-bit platforms.
- Where OpenJ9 replaces JDK Java classes with its own, a program sees HotSpot's classes. Line numbers in stack traces and messages when a library is not found can differ.
- Error messages for class file and linking errors (`VerifyError`, `ClassFormatError`, `NoSuchMethodError`, `IllegalAccessError`) are HotSpot's.
- OpenJ9's own threads other than the Finalizer thread, and what its management beans report.
- IBM Semeru gives digests and AES to OpenSSL. Here, the JDK's Java code and [HotSpot's intrinsics](compiler.md#hotspots-intrinsics) do that work, with the same results.
- The age at which it releases a soft reference, and the files it writes on an `OutOfMemoryError`.
