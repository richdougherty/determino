# Memory models

Each machine has one memory model, chosen with `memory=` in `world.java(...)`. The model decides what a thread's load can return.

| `memory=` | Models | Loads and stores can | `os.arch` |
|---|---|---|---|
| `"plain"` (default) | one memory | act in program order only | `amd64` |
| `"x86"` | store buffers | let a store wait while later loads proceed | `amd64` |
| `"s390x"` | IBM Z: store buffers that a thread cannot read from | as `x86` | `s390x` |
| `"views"` | C11-style views; weaker than x86, close to ARM | also return an older value | `amd64` |
| `"jam"` | JAM: what Java's access modes promise, and no more | as `views`, and lose ordering through a reference | `amd64` |
| `"arm"` | 64-bit ARM, code of HotSpot's C2 | also be put off, and show load buffering | `aarch64` |
| `"arm-interpreted"` | the same, code of HotSpot's interpreter | as `arm`, with different barriers | `aarch64` |
| `"arm-8.0"`, `"arm-8.0-interpreted"` | ARMv8.0, no atomic instructions | as `arm` | `aarch64` |
| `"arm-neoverse"`, `"arm-neoverse-interpreted"` | where JDK 25 builds some barriers from two weaker ones | as `arm` | `aarch64` |
| `"arm-mixed"`, `"arm-8.0-mixed"`, `"arm-neoverse-mixed"` | each thread by how its method runs | as `arm` | `aarch64` |
| `"riscv"`, `"riscv-interpreted"`, `"riscv-mixed"` | 64-bit RISC-V, the same three ways of running; HotSpot only | as `arm` | `riscv64` |
| `"power"`, `"power-interpreted"`, `"power-mixed"` | 64-bit POWER, the same three ways of running | as `arm`, and reach one thread before another | `ppc64le` |
| `"armv7"`, `"armv7-interpreted"`, `"armv7-mixed"` | 32-bit ARMv7, the same three ways; always [32 bits](#32-bits) | as `arm`, and reach one thread before another | `arm` |

`os.arch` is for 64 bits, except for `armv7`. With `bits=32`, see [32 bits](#32-bits).

## Accesses

- Memory consists of bytes. A load or store accesses 1, 2, 4, or 8 bytes at an address that is a multiple of its size, and is never seen in part. On 32 bits, a plain `long` or `double` is [two accesses of 4 bytes](jvm.md#32-bits).
- The JDK's Java code splits unaligned accesses into aligned ones, and that code runs as written. HotSpot's compiled code may do one access instead.
- A plain `Unsafe` access that is not at such a multiple runs through the same code, so another thread can see part of it. One with an ordering, or a compare-and-swap, stops by name.
- Native method returns and class initialization have their own ordering; see [jvm.md](jvm.md#native-methods).

## `plain`

One memory that all threads see at once.

## `x86`

Store buffers work as in the Intel SDM. If the newest waiting store that overlaps a load holds only part of its bytes, the load cannot happen until that store reaches memory (Intel's optimization manual, on store forwarding). The step `drain 0/0/1` (machine/process/thread) lets a thread's oldest waiting store reach memory.

HotSpot's interpreter calls a native method through a wrapper that has a full barrier on the way back: the thread's stores have reached memory before it goes on. That holds on every memory. It also holds for the JDK's native methods that the compilers have in place with no call (`Object.getClass`, the methods of `Unsafe`), where the program's own interpreted method calls one: the interpreter has a barrier there and compiled code has none. Where the JDK's code is between, as with a `VarHandle` or the atomic classes, there is no barrier in either: that code can be compiled while the program's is not. `Thread.currentThread`, the checksums of `CRC32` and the bit conversions of `Float` and `Double` have no barrier.

Monitors on `x86`:

- Entering a monitor, and leaving one for good, wait until the thread's stores have reached memory: HotSpot does both with a locked instruction.
- Leaving a monitor that the thread still holds afterwards (it had entered it twice) does not wait. No JVM uses a locked instruction there, except the interpreter of OpenJ9 on JDK 24 and later, so a store from inside the inner region can still be waiting when the thread loads next.
- OpenJ9 leaves a monitor that no other thread has asked for with a plain store. The step `later 0/0/1` lets the thread go on at such an exit: the release then waits in the buffer behind the thread's earlier stores, and no other thread gets the monitor until a `drain` step has let it reach memory.
- HotSpot 21's compiled code (C2) leaves a monitor that a thread waits on (`wait()`), and that no thread stands in line for, with a plain store. The step `later 0/0/1` lets the thread go on there, as for OpenJ9: the release waits in the buffer behind the thread's earlier stores. The interpreter and JDK 25 use a locked instruction or a barrier.
- Entering a monitor that the thread already holds waits for the thread's stores on JDK 21, which tries a locked instruction first. JDK 25 looks in the thread's own list of held monitors, so its stores can still be waiting. For a monitor that a thread waits on, both wait. OpenJ9's interpreter waits, and its compiled code does not.
- OpenJ9 reserves the monitor of a `StringBuffer` or a `Random` for the first thread that enters it. That thread's compiled code then enters and leaves it without waiting for its stores. See [OpenJ9](openj9.md#monitors-reserved-for-one-thread).
- The same holds for a monitor that was let go while another thread stood before it: HotSpot may keep such a monitor inflated for a while, so JDK 21's compiled code can leave it with a plain store later, when no thread is near. Whether it is still inflated then is not modelled: `later` is one of the two ways.

## `s390x`

A model of IBM's z/Architecture (Principles of Operation), 64 bits only. It works like `x86`, with the same `drain` steps, but differs in two points:

- A thread cannot load from a place while its own store to it is waiting. On x86 it takes the value from the buffer, on `s390x` the store has to reach memory first. After `x = 1; r = x;` every other thread therefore sees `x == 1`, while on x86 the store can still be waiting.
- Numbers in memory are big-endian: the first byte is the highest one. `ByteOrder.nativeOrder()` is `BIG_ENDIAN`, and a program sees the difference through `Unsafe`, native memory, and `VarHandle` views of a `byte[]`. In a [native method written in Python](../../guides/native-libraries.md), `call.read` returns the bytes as they are, so use `int.from_bytes(..., "big")`.

The rest of the model is that of `x86`, for HotSpot and for OpenJ9, with the monitor rules listed there.

Any JDK of the [supported versions](README.md) for Linux runs on it, because its classes are the same for all processors. A JDK built for s390x also works, such as IBM Semeru 21: about 100 test programs print the same with it as on the real Semeru for s390x under QEMU, with known differences that the machine has on x86 as well. HotSpot on s390x has not been compared with a real one. Its stack frames are counted as on ARM.

## `views`

A load may see an older value unless something orders it after a newer one. It follows C11 models with views.

- It has plain, acquire/release, and volatile accesses; full, load, and store fences; compare-and-swap; `final` fields (through the constructor's store fence); and dependent loads through a reference.
- Histories are kept per cell of eight bytes, while what a thread has seen is kept per byte. A store to one byte says nothing about its neighbour. A load over several bytes can see one half new and the other old.
- A plain store stays behind an earlier acquiring load, and so behind a volatile store before a volatile load or a compare-and-swap.
- All volatile accesses, locks, and full fences share one order (JLS 17.4.4).
- Compare-and-swap is always volatile. The end of class initialization is seen by all threads at once.
- `thread.load_older(n)`, or the step `older 0/0/1/1`, makes a thread's load see the value n stores older (here one).

Checked: all programs of two threads with three volatile accesses each, and of three threads with two each, on two words (4,096 programs each), run in all interleavings with all older values, give the same outcomes as on `plain`. All interleavings of programs that mix halves and whole words also give the same outcomes: two threads with two volatile accesses each, and three with one each. Larger programs are not covered.

## `jam`

`"jam"` is for code that must be right under Java's rules, not only on today's processors. It models no processor: it enforces only the ordering that the access modes of a `VarHandle` promise (plain, opaque, acquire and release, volatile), and no more. "JAM" is what Bender and Palsberg call these rules in "A Formalization of Java's Concurrent Access Modes" (2019), after Doug Lea's "Using JDK 9 Memory Order Modes".

It matches `views` with these differences:

- **A reference gives no order.** A thread that reads an object's reference plainly can see an old value in its fields, even though no processor here shows that. Reading the reference with acquire or volatile mode gives the order.
- **`final` fields are the exception** (JLS 17.5). When a constructor ends, it freezes the `final` fields that its class declares. A thread that gets a reference stored after that point sees those fields, and everything reached through them, at least as they were at the freeze. The guarantee does not cover the object's other fields, other objects, or a reference that escaped before the constructor ended. In compiled code, the end of a constructor does not name its object, so there the freeze covers everything the thread has stored so far. Setting a `final` field through reflection does not freeze it again.
- **A compare-and-swap has the strength of its name.** `weakCompareAndSetPlain` orders nothing. The acquiring variant has a plain store, and the releasing variant has a plain load. On `views`, all are volatile.
- **A weak compare-and-swap can fail for no reason.** That is a second way for the thread to take its step.

For example, one thread fills an object's field and stores the object with `setRelease`. A reader that loads it plainly gets the object and can see the field's old value. On `views`, `arm`, and `power`, it cannot.

Where the paper and today's processors differ:

- In the paper, a volatile store comes before everything after it, and so does a compare-and-swap. On ARM, a later plain access can go ahead of either, and it can on `jam` too.
- In the paper, two plain loads can both be put off behind the stores that follow them (load buffering). `jam` cannot do this, as `views` [cannot](#not-modelled-or-simpler).

## `arm` and its variants

An ARM processor, running the instructions that HotSpot of JDK 21 or 25 uses for Java's accesses. `arm` is HotSpot's compiled code (C2), and `arm-interpreted` is its interpreter.

- `arm-8.0` is a processor without atomic instructions (a Raspberry Pi 4, the first Graviton), where a compare-and-swap is a loop of a load-exclusive and a store-exclusive.
- With `-mixed` memory models, each thread's accesses follow how its current method runs (see [compiler.md](compiler.md)). The others treat all code as compiled, or all as interpreted with `-interpreted`.

### Permitted reorderings

- There is one memory. A store goes out at some point and is then seen by all (except on [`armv7`](#32-bits)).
- A load can return the newest value or an older one, but none older than what the thread must already have seen.
- A thread can put off a load or store and continue: the store goes out later, and the load gets its value later. It can do the same with a compare-and-swap (all of it, or only its store) and with leaving a monitor, where HotSpot's instructions allow it.
- A value that is not loaded yet can be moved and calculated with; what is computed from it is not loaded yet either. The thread waits for it when it needs it for a branch or an address.
- A load whose address came from another load stays behind that load. A load behind a branch does not have to wait.
- `arm` can show load buffering: a load that sees a store made later in the run.

### Steps

| Step | In Python | What it does |
|---|---|---|
| `later 0/0/1` | `thread.defer()` | thread 1 puts off its next load, store, compare-and-swap, or unlock |
| `late 0/0/1/0/0` | `world.step(...)` | something put off happens now: 4th number selects which (0 oldest), 5th selects which value a load sees (0 newest) |
| `older 0/0/1/1` | `thread.load_older(1)` | as on `views`, for a load, and also for a compare-and-swap |

`world.possible_steps()` lists these steps when they are possible. `machine.look("threads")` shows a value that is not loaded yet as 0.

### Compiled code, interpreter and JDK versions

- A volatile store followed by a plain load of another place can be reordered in compiled code, not in the interpreter.
- In JDK 21 compiled code, a constructor that stores to a `final` field ends with a full barrier. A constructor that does not store to a `final` field itself emits no barrier in compiled code, even if it calls another constructor that does. The interpreter and JDK 25 emit a store-only barrier, so a subsequent load can be reordered before it.
- The interpreter has a barrier for stores at every `return` of a `void` method and behind every object or array that it makes, so a store after one of these is not seen before a store ahead of it. Compiled code has none there.
- On JDK 25, entering a monitor lets an earlier plain store move into the monitor; on JDK 21 it does not. This was read in HotSpot's sources; it has not been seen in compiled code.
- A store after a monitor can be seen before what was stored inside it, except in JDK 21's interpreter, which leaves a monitor using an atomic instruction that acts as a barrier.
- Leaving a monitor that a thread waits on (`wait()`) has a full barrier behind it, except in JDK 21's compiled code.
- `compareAndSet` is a barrier on `arm`. In compiled code on `arm-8.0`, it is not: a store before it and a store after it can be seen in reverse order, and so can its own store and a later load.
- Compiled code uses weaker instructions for the plain, acquire, and release forms of `weakCompareAndSet`; all three still release. The interpreter uses one form for all modes, with a barrier behind it, and on `arm-8.0` one before it too. A weak compare-and-swap fails for no reason only in compiled code on `arm-8.0`.
- On JDK 28, C1's code has a load that acquires for a volatile load and a store that releases for a volatile store, as C2's code does. A volatile store followed by a plain load can then be reordered there too. On JDK 21 and 25, C1's code has barriers around a plain access.
- An opaque access (`getOpaque`, `setOpaque`) is a plain load or store in compiled code. On `arm-interpreted` it is a volatile one: the JDK's Java code calls the volatile method, and the interpreter runs that code. On `arm-mixed` it is always plain, because the JDK's code can be compiled while the program's is not.

### How it was checked

- Processor alone: 73 named small programs and 6,200 random ones (3,200 mixing 4-byte and 8-byte accesses) give the same outcomes as an earlier model of ours, which was compared with Arm's published model (herd7). With compare-and-swaps of every kind, 110 named and 4,561 random programs were compared, and one differs: the first of `arm`'s [differences](#not-modelled-or-simpler). Larger programs are not covered.
- Through the JVM: small two-thread Java programs (store buffering, message passing, load buffering, and variants with volatiles, monitors, `final` fields, compare-and-swaps, and arithmetic) run in all orders of their loads and stores, with everything that can be put off or seen old, and the result sets are compared. In two cases that ask only whether `0,0` or `0,10` can occur, the search stops when that result is found. The JDK's own code is not varied: its loads and stores act in program order in these tests.
- JDK library, thread pools, timed waits, virtual threads, and JDK 25 monitors: output was compared against a real JVM in 60 random schedules each on `arm`. The test suite runs 2 or 3 schedules of each.

## `riscv`

A 64-bit RISC-V processor (RVWMO, the memory model of the unprivileged manual, not the stricter Ztso) running the instructions that HotSpot of JDK 17, 21, 25 or 28 uses. For JDK 17 they are those of OpenJDK's RISC-V port of that version; its compiled code, compare-and-swaps, and monitors have the same fences as JDK 21's. OpenJ9 on RISC-V is not modelled: `jvm="openj9"` with this memory is an error.

RVWMO orders the same pairs of accesses as 64-bit ARM, so `riscv` permits the same reorderings as [`arm`](#permitted-reorderings) with the same steps. HotSpot uses different instructions on RISC-V: it emits a fence next to a plain load or store, whereas on ARM it uses load-acquire and store-release instructions.

| Java | C2 (`riscv`) | Interpreter (`riscv-interpreted`) |
|---|---|---|
| Volatile load, `getAcquire` | load, `fence r,rw` | the same |
| Volatile store | `fence rw,w`, store, `fence w,r` | `fence rw,w`, store, `fence w,rw` |
| `setRelease` | `fence rw,w`, store | as a volatile store |
| `acquireFence`, `releaseFence`, `storeStoreFence` | `fence r,rw`, `fence rw,w`, `fence w,w` | the same |
| End of a constructor that stores to a `final` field | JDK 21: `fence rw,w`; JDK 25: `fence w,w` | `fence w,w` |

C1 puts `fence rw,rw` behind a volatile store, which orders the same accesses as the interpreter's fences.

Programs can therefore behave differently from `arm`:

- A plain load after a volatile store stays behind it in compiled code too. On `arm`, it can pass the volatile store.
- A plain store after a volatile store can pass it in compiled code, as on `arm`.
- After the constructor of an object with a `final` field, a later load can run early on JDK 21 too. JDK 21's code for ARM has a full barrier there.
- A store after a monitor stays behind what was stored inside it. The monitor is left with a store-conditional, and a branch on its result holds later stores back. On `arm`, the store can pass. Only JDK 21's compiled code, where threads wait on the monitor or have met at it, leaves the monitor with a plain store that a later store can pass.
- Compare-and-swaps are pairs of a load-reserved and a store-conditional. The store always releases. A volatile compare-and-swap keeps everything before it ahead of everything after it. A weak compare-and-swap can fail for no reason in compiled code.
- On JDK 28, a volatile compare-and-swap in compiled code that stores nothing is only a load that acquires.
- A thread cannot load the value that its own compare-and-swap stored before all others can. On `arm-8.0`, it can.
- There are no vectors, as on a processor without the extension V: loops have single accesses, and `SPECIES_PREFERRED` has 64 bits.

Simplifications: `getAndAdd` and `getAndSet` are pairs here, whereas HotSpot uses a single instruction. HotSpot merges two adjacent fences into one combined fence, which can be stronger; here they remain two. Stack frames are counted as on ARM.

### How it was checked

- Processor alone: 47 named small programs and 12,600 random ones, covering every kind of fence, dependencies, branches, load-reserved and store-conditional pairs, and atomic instructions, have the exact outcomes that RVWMO allows. Another program lists those outcomes and was compared with herd7. 647 of the programs are in the test suite.
- Through the JVM: 25 two-thread Java programs in all orders of their loads and stores, in compiled code and in the interpreter, have the outcomes that follow from HotSpot's sources and RVWMO, worked out by hand. Seven of them were also run on JDK 17.
- Nothing was compared with a real RISC-V machine.

## `power`

A POWER processor, running the instructions that HotSpot of JDK 21 or 25 uses for Java's accesses: compiled code (C2), the interpreter, or each thread by how its current method runs.

On `power`, a store reaches each thread independently. Two threads can disagree on which of two stores to different places came first; on x86 and ARM they cannot.

### Barriers

| Instruction | What it does |
|---|---|
| `lwsync` | what its thread had before it reaches every other thread before what comes after; does not keep a load behind a store |
| `sync` | the thread waits until all threads have seen what it had |
| `isync`, after a load or a compare-and-swap | later loads are no older than that access |

The interpreter has an `lwsync` at every `return` of a `void` method and behind every object or array that it makes. Compiled code has none there.

| Java | Compiled | Interpreted, if different |
|---|---|---|
| volatile load | `sync` before, `isync` after | |
| volatile store | `lwsync` before, nothing after | |
| acquiring load | `isync` after | as a volatile load |
| releasing store | `lwsync` before | |
| opaque access | plain | as a volatile one, on `power-interpreted` only |
| `compareAndSet` | `sync`, a loop, `isync` | `sync`, a loop, `sync` |
| `fullFence` | `sync` | |
| other fences | `lwsync` | `sync` |
| End of a constructor that stores to a `final` or `volatile` field | `lwsync` | |
| taking a monitor | a loop and `isync`; on JDK 21 with `lwsync` before | |
| leaving a monitor | `lwsync`, then a store | |

Code of C1 has an `lwsync` after a volatile load, in place of the `isync`.

As a result:

- After a compiled `compareAndSet` of `x`, a plain store of `y` can be seen by another thread before `x` is.
- A volatile store followed by a plain load can be reordered.
- With volatile `v` and `w`, `v = 1; w = 1` alongside `w = 2; r = v` can end with `r` as 0 and `w` as 2, which no single order of the four accesses gives. Java does not allow this; this is [JDK-8262877](https://bugs.openjdk.org/browse/JDK-8262877).

### Steps

- `reach 0/0/7/2` (machine/process/number/thread): store or barrier number 7 reaches thread 2. `world.possible_steps()` lists those that are possible, and `machine.look("memory")` shows which threads have not received what.
- A store can happen in two ways. With `thread.step()`, all threads get it at once, so a plain run matches plain memory. With `thread.load_older(1)`, only its own thread has it. A `sync` before an access can go out by itself on the last of its `older` steps, and the thread then waits.
- `later` and `late` put off loads and stores, as on `arm`.

### How it was checked

There was no real POWER machine to compare against.

- Processor alone: outcomes match an earlier model of ours on 11 programs with HotSpot's volatile accesses, a chain of three threads, and about 3,900 random programs. That earlier model was compared with herd7 and published results from real machines.
- Through the JVM: 30 small two-thread programs were run in all orders of their accesses and of what reaches which thread. Expected results were worked out from HotSpot's barriers beforehand. The JDK's own code is not varied.

## 32 bits

For how to get a 32-bit machine and what else differs, see [the JVM on 32 bits](jvm.md#32-bits). The processor follows `memory=`:

| `memory=` with 32 bits | Processor | `os.arch` |
|---|---|---|
| `plain`, `x86`, `views` | 32-bit x86 | `i386` |
| `arm` and its variants | ARMv8, running 32-bit code | `arm` |
| `armv7` and its variants | ARMv7, always 32 bits | `arm` |

`power` with 32 bits is rejected with an error: HotSpot has no such port.

### Barriers on 32-bit ARM

Where the 64-bit port uses acquiring loads and releasing stores, HotSpot's 32-bit ARM port uses plain accesses and a full barrier, `dmb`.

The interpreter has a barrier for stores behind every object or array that it makes, and none at a `return`.

| Java | 32-bit ARM |
|---|---|
| volatile or acquiring load | `dmb` after |
| volatile store | `dmb` before and after |
| releasing store | `dmb` before; interpreted, before and after |
| opaque access | plain; on `armv7-interpreted`, as a volatile one |
| `compareAndSet` | `dmb`, a loop of a load-exclusive and a store-exclusive, `dmb` |
| `weakCompareAndSet` of any mode | the same: it never fails for no reason |
| fences | `dmb`; between stores only, `dmb st` |
| End of a constructor that stores to a `final` field | JDK 21: `dmb` (compiled), `dmb st` (interpreted); JDK 25: `dmb st` (compiled), none (interpreted) ([JDK-8333957](https://bugs.openjdk.org/browse/JDK-8333957)) |
| monitor | `dmb` after taking, and before and after leaving |
| monitor the thread already holds | taking it: nothing on JDK 21, `dmb` on 25; leaving it: nothing |

- A volatile store followed by a plain load of another place stays in order in compiled code too, unlike on 64-bit `arm`.
- On `armv7`, a store can reach one thread before another, as on `power`, with the same steps (`reach`, `older`, `later`, `late`). Two threads can disagree on the order of two stores by two others unless a `dmb` separates their loads. ARMv8 processors do not do this, even when running 32-bit code.
- `dmb st` keeps stores behind earlier stores and lets loads pass. On `armv7`, the thread's later stores wait until its earlier ones have reached all threads; loads proceed.

### How it was checked

- The two halves of a `long`: all orders of two threads, one storing and one loading, on `plain`, `x86`, `views`, and `arm`.
- The barriers were read in the port's source code for JDK 21 and 25, and for 21 also in the code C2 generates. No ARM processor took part.
- `armv7` processor alone: 374 small programs of two to four threads (named and random) match the outcomes herd7 gives with its ARMv7 model, `arm.cat`. Seven more were too large for us to run.
- 32-bit ARM through the JVM: no real machine was compared. 20 small two-thread programs were run in all orders, compiled and interpreted, on 32-bit `arm` and on `armv7`. Expected results were worked out from the barriers beforehand.

## Settling

`views` retains every older value, and each ordered store carries a copy of its thread's view, so runs with many stores become slow and consume more memory. `arm`, `riscv`, and `power` also retain older values; memory does not discard them automatically. Calling `machine.flush_stores()` or taking the `settle 0` step commits all pending stores to memory and makes them visible to all threads. That represents one possible execution; values from before settling can no longer be read. On `x86`, settling drains the store buffers. On `arm`, deferred operations complete first. On `power`, all in-flight operations arrive. `world.possible_steps()` does not list this step.

`world.run(...)` settles automatically once a process has performed 262,144 stores since the last settle, allowing long runs in bounded memory. No processor lags that far behind, and every garbage collection also settles. Runs that hold a thread (`hold` or `only`) do not settle automatically, so the held thread can still read older values. To preserve older values in other cases, advance the run with `world.step(...)`.

## In order for a while

`machine.sequentially_consistent()` makes every load and store happen at once for all threads, regardless of the machine's memory model, until `machine.sequentially_consistent(False)`. In Java: `machine.sequentiallyConsistent(true)`. The steps are `order m/p/plain` and `order m/p/own`; each starts by settling.

- Every processor here allows that single order, so what happens can happen on a real machine. All other orders are left out: no store waits, no old value is seen, and nothing is put off.
- The machine stays what it is: `os.arch`, the JVM's processor-specific code, and the barriers its compiler leaves out stay the same.
- Use it for a part of a run that is not under test; it is much faster on `arm`, `views`, and especially `power`. A bug in that part that needs another order cannot show. `machine.fast_forward()` does this [together with other things](../../guides/tests.md#go-quickly-to-the-code-under-test).
- It applies to the whole process. Two threads with different rules at the same time would be a machine nobody has.

## Other effects on memory

- A [collection](jvm.md#references-finalizers-and-garbage-collection) requires all stores in memory, and all threads have then seen them.
- A store to a [mapped file](files.md#mapped-files) is in the file at the step in which it reaches memory.
- [Compiled code](compiler.md) loads and stores through the memory model, so its reorderings add to the processor's.

## Not modelled, or simpler

Our `views` model, and `jam` with it, cannot reproduce some things a processor may do:

- a load that sees a store made later in the run (load buffering);
- two stores to one cell taking another order than the one in which they were made;
- two threads that each load all eight bytes of a cell disagreeing about which half was stored first (stores to a cell have one order, which a multi-byte load sees: a simplification);
- a weak compare-and-swap failing for no reason (`jam` can do this).

`views` is also too weak in two places. A load whose address was made from an earlier load via a number, such as an array index, can see an older value here, whereas on AArch64 it cannot; `arm` does not show this. After `VarHandle.acquireFence` or `loadLoadFence` alone, a thread that sees a plain store by this thread may still not see what this thread read before it. The C11 rules, which Java's fences are named after, allow that, while AArch64 does not do it.

Our `arm` model cannot reproduce some things a processor or HotSpot may do:

- a compare-and-swap that fails, in a thread that has gone on without it, from a value that arrived after a later store by that thread was seen (the two must be separated only by a store barrier, and the compare-and-swap must be plain or release on a processor with atomic instructions);
- a load that reads the new value of its own thread's compare-and-swap before that compare-and-swap has loaded the old value;
- a system call going ahead while the thread has something put off.

HotSpot does some things that the machine here does more simply, on any memory:

- On 32-bit ARM, the interpreter of JDK 21 has its barrier of stores behind each store to a `final` field. Here the barrier stands at the constructor's end, so a store to another field behind the last `final` one is kept before later stores too.
- HotSpot's interpreter has barriers for its own data, and some of them order the program's accesses too. With JDK 17 and 21 on AArch64 and RISC-V, an access to an instance field that has run before begins with a barrier for loads. On RISC-V up to JDK 25, and on 32-bit ARM, there are also barriers at accesses to static fields, calls, and `new`. Here they are left out, so interpreted code can show two plain loads out of order in a place where the real interpreter keeps them in order.
- With the quirk [`large-copy-streams`](quirks.md), the copy's own stores reach memory in the order in which they were made. A processor may send them out of order until the fence at the copy's end.
- A monitor is inflated here while a thread waits on it, and may be after threads met at it. HotSpot also inflates a monitor for its identity hash code, and deflates one that has been quiet for a while; neither is modelled.

Our `power` model cannot reproduce:

- a compare-and-swap that is deferred: it is done whole;
- a system call, or a thread's end, while a store that the thread made or saw is not everywhere yet;
- bytes from the kernel reaching some threads before others.

It also allows a little more than the processor: an `isync` waits only for the load or compare-and-swap before it, not for every earlier branch. It is also slow when one place is stored to very often without a barrier.

With an x86 JDK image, the JDK's platform constants (such as `UnixConstants`) stay those of x86 on an ARM memory model. An ARM JDK can be given with `jdk=`.

In the code: `crates/memory/src/lib.rs`, `crates/memory/src/arm.rs`, `crates/memory/src/power.rs`, `crates/memory/src/hotspot.rs`, `crates/jvm/src/jvm/slots.rs`.
