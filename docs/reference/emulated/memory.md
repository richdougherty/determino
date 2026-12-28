# Memory models

Each machine has one memory model, chosen with `memory=` in `world.java(...)`, which decides what a thread's load can
give.

| `memory=` | Models | Loads and stores can | `os.arch` |
|---|---|---|---|
| `"plain"` (default) | one memory | act in program order only | `amd64` |
| `"x86"` | store buffers | have a store wait while later loads go on | `amd64` |
| `"views"` | C11-style views; weaker than x86, near ARM | also give an older value | `amd64` |
| `"jam"` | JAM: what Java's access modes promise, and no more | as `views`, and lose the order through a reference | `amd64` |
| `"arm"` | 64-bit ARM, code of HotSpot's C2 | also be put off, and load buffering | `aarch64` |
| `"arm-interpreted"` | the same, code of HotSpot's interpreter | as `arm`, with other barriers | `aarch64` |
| `"arm-8.0"`, `"arm-8.0-interpreted"` | ARMv8.0, no atomic instructions | as `arm` | `aarch64` |
| `"arm-neoverse"`, `"arm-neoverse-interpreted"` | where JDK 25 makes some barriers of two weaker ones | as `arm` | `aarch64` |
| `"arm-mixed"`, `"arm-8.0-mixed"`, `"arm-neoverse-mixed"` | each thread by how its method runs | as `arm` | `aarch64` |
| `"power"`, `"power-interpreted"`, `"power-mixed"` | 64-bit POWER, the same three ways of running | as `arm`, and reach one thread before another | `ppc64le` |
| `"armv7"`, `"armv7-interpreted"`, `"armv7-mixed"` | 32-bit ARMv7, the same three ways; always [32 bits](#32-bits) | as `arm`, and reach one thread before another | `arm` |

`os.arch` is that of 64 bits, but for `armv7`. With `bits=32` see [32 bits](#32-bits).

## Accesses

- Memory is bytes. A load or store is of 1, 2, 4 or 8 bytes, at an address that is a multiple of its size, and is
  never seen in part. On 32 bits a plain `long` or `double` is [two of 4 bytes](jvm.md#32-bits).
- The JDK's Java code splits unaligned accesses into aligned ones, and that code runs as it is; HotSpot's compiled
  code may do one access instead.
- A plain `Unsafe` access that is not at such a multiple goes through the same code, so another thread can see a part
  of it. One with an ordering, or a compare-and-swap, stops by name.
- Native method returns and class initialization have their own ordering: see [jvm.md](jvm.md#native-methods).

## `plain`

One memory that all threads see at once.

## `x86`

Store buffers, as in the Intel SDM. If the newest waiting store that overlaps a load holds only a part of its bytes,
the load cannot happen until that store has reached memory (Intel's optimization manual, on store forwarding). The step
`drain 0/0/1` (machine/process/thread) lets a thread's oldest waiting store reach memory.

## `views`

A load may see an older value unless something orders it after a newer one. It is in the manner of C11 models with
views.

- It has plain, acquire/release and volatile accesses; full, load and store fences; compare-and-swap; `final` fields,
  through the constructor's store fence; and dependent loads through a reference.
- Histories are kept for each cell of eight bytes, but what a thread has seen is kept for each byte. So a store to one
  byte says nothing about its neighbour. A load over several bytes can see one half new and the other old.
- A plain store stays behind an acquiring load before it, and so behind a volatile store before a volatile load or a
  compare-and-swap.
- All volatile accesses, locks and full fences have one order (JLS 17.4.4).
- Compare-and-swap is always as volatile. The end of a class's initialization is seen by all threads at once.
- `thread.older(n)`, the step `older 0/0/1/1`, makes a thread's load see the value n stores older (here one).

Checked: all programs of two threads with three volatile accesses each, and of three threads with two each, on two
words (4,096 programs each), in all interleavings with all older values, give the same outcomes as on `plain`. So do
all interleavings of programs that mix halves and whole words: two threads with two volatile accesses each, and three
with one each. Larger programs are not covered.

## `jam`

`"jam"` is for code that should be right by Java's rules, and not only on the processors of today. It is no processor: it has the
order that the access modes of a `VarHandle` promise (plain, opaque, acquire and release, volatile), and no more. "JAM" is what Bender and
Palsberg call these rules in "A Formalization of Java's Concurrent Access Modes" (2019), after Doug Lea's "Using JDK 9 Memory Order Modes".

It is `views` with these differences:

- **A reference gives no order.** Who reads an object's reference plainly can see an old value in its fields, though no processor here
  shows that. To read the reference with acquire, or as volatile, gives the order.
- **`final` fields are the exception**: they are seen as they were at the constructor's end, and so is what they lead to.
  Simple: the object's other fields are too, where they were stored before that.
- **A compare-and-swap has the strength of its name.** `weakCompareAndSetPlain` orders nothing, the acquiring one is a plain
  store and the releasing one a plain load. On `views` all are volatile.
- **A weak compare-and-swap can fail for no reason.** That is a second way for the thread to take its step.

For example, one thread fills an object's field and stores the object with `setRelease`. A reader that loads it plainly gets the object, and in it the
field's old value. On `views`, `arm` and `power` it doesn't.

Where the paper and today's processors differ:

- By the paper a volatile store comes before all that follows it, and so does a compare-and-swap. On ARM a later plain access can go
  ahead of either, and so it can on `jam`.
- By the paper two plain loads can both be put off, each behind the store that follows it (load buffering). `jam` can't, as `views`
  [can't](#not-modelled-or-simpler).

## `arm` and its variants

An ARM processor, running what HotSpot makes of Java's accesses, with JDK 21 or 25. `arm` is HotSpot's compiled code
(C2) and `arm-interpreted` its interpreter.

- `arm-8.0` is a processor without atomic instructions (a Raspberry Pi 4, the first Graviton), where a
  compare-and-swap is a loop of a load-exclusive and a store-exclusive.
- With the `-mixed` memories each thread's accesses go by what its current method is run by (see
  [compiler.md](compiler.md)). The others treat all code as compiled, or all as interpreted with `-interpreted`.

### What can happen

- There is one memory. A store goes out at some moment and is then seen by all (but on [`armv7`](#32-bits)).
- A load may give the newest value or an older one, but none older than what the thread must already have seen.
- A thread may put a load or store off and go on: the store goes out later, and the load gets its value later. So may
  it with a compare-and-swap (all of it, or only its store) and with leaving a monitor, where HotSpot's instructions
  allow that.
- A value that is not loaded yet can be moved about and calculated with; what is made of it is not there yet either.
  The thread waits for it when it needs it for a branch or an address.
- A load whose address came from another load stays behind that one; a load behind a branch does not have to.
- `arm` can show load buffering: a load that sees a store made later in the run.

### Steps

| Step | In Python | What it does |
|---|---|---|
| `later 0/0/1` | `thread.put_off()` | thread 1 puts its next load, store, compare-and-swap or unlock off |
| `late 0/0/1/0/0` | `world.step(...)` | something put off happens now: 4th number which (0 oldest), 5th which value a load sees (0 newest) |
| `older 0/0/1/1` | `thread.older(1)` | as on `views`, for a load, and also for a compare-and-swap |

`world.can()` lists these when they are possible. `machine.look("threads")` shows a value that is not loaded yet as 0.

### Compiled code, interpreter and JDK versions

- A volatile store and then a plain load of another place can be out of order in compiled code, not in the
  interpreter.
- After the constructor of an object with a `final` field, JDK 21's compiled code has a barrier for everything. The
  interpreter and JDK 25 have one for stores only, so a later load can be early.
- On JDK 25, entering a monitor lets an earlier plain store into the monitor; on JDK 21 it does not. This was read in
  HotSpot's sources; it has not been seen in compiled code.
- A store after a monitor can be seen before what was stored in it, but not with JDK 21's interpreter, which leaves a
  monitor by an atomic instruction that is a barrier.
- `compareAndSet` is a barrier on `arm`. In compiled code on `arm-8.0` it is not: a store before it and one after it
  can be seen the other way round, and so can a store in it and a later load.
- Compiled code has weaker instructions for the plain, acquire and release forms of `weakCompareAndSet`; all of them
  still release. The interpreter has one for all, with a barrier behind it, and on `arm-8.0` one before it too. A weak
  one fails for no reason only in compiled code on `arm-8.0`.

### How it was checked

- The processor alone: 73 named small programs and 6,200 random ones (3,200 of them mix accesses of 4 and 8 bytes)
  have the same outcomes as an earlier model of ours, which was itself compared with Arm's published model (herd7). With
  compare-and-swaps of every kind, 110 named and 4,561 random programs were compared, and one differs: the first
  of `arm`'s [differences](#not-modelled-or-simpler). Larger programs are not covered.
- Through the JVM: small Java programs of two threads (store buffering, message passing, load buffering, and forms
  with volatiles, monitors, `final` fields, compare-and-swaps and arithmetic) are run in all orders of their loads and
  stores, with everything that can be put off or seen old, and the sets of results compared. In two cases, which ask
  only whether `0,0` or `0,10` can come up, the search stops when that result is found. The JDK's own code is not
  varied: its loads and stores act in program order in these tests.
- The JDK's library, thread pools, timed waits, virtual threads and the monitors of JDK 25: output was held against a
  real JVM's in 60 random orders each on `arm`. The test suite runs 2 or 3 orders of each.

## `power`

A POWER processor, running what HotSpot makes of Java's accesses, with JDK 21 or 25: compiled code (C2), the interpreter, or each thread by what it runs now.

Here a store reaches each thread by itself. So two threads can disagree about which of two stores, to different places, came first; on x86 and ARM they can't.

### Barriers

| Instruction | What it does |
|---|---|
| `lwsync` | what its thread had before it reaches any other thread before what comes after; it doesn't keep a load behind a store |
| `sync` | the thread waits until all threads have what it had |
| `isync`, after a load or a compare-and-swap | later loads aren't older than that |

| Java | Compiled | Interpreted, if different |
|---|---|---|
| volatile load | `sync` before, `isync` after | |
| volatile store | `lwsync` before, nothing after | |
| acquiring load | `isync` after | as a volatile load |
| releasing store | `lwsync` before | |
| `compareAndSet` | `sync`, a loop, `isync` | `sync`, a loop, `sync` |
| `fullFence` | `sync` | |
| other fences | `lwsync` | `sync` |
| end of a constructor with `final` fields | `lwsync` | |
| taking a monitor | a loop and `isync`; on JDK 21 with `lwsync` before | |
| leaving a monitor | `lwsync`, then a store | |

So:

- After a compiled `compareAndSet` of `x`, a plain store of `y` can be seen by another thread before `x` is.
- A volatile store and a plain load after it can be the other way round.
- With volatile `v` and `w`, `v = 1; w = 1` beside `w = 2; r = v` can end with `r` 0 and `w` 2, which no single order of the four gives. Java doesn't allow it; this is [JDK-8262877](https://bugs.openjdk.org/browse/JDK-8262877).

### Steps

- `reach 0/0/7/2` (machine/process/number/thread): the store or barrier with number 7 reaches thread 2. `world.can()` lists those that can, and `machine.look("memory")` who hasn't got what.
- A store can be done in two ways. As usual (`thread.step()`) all threads get it at once, so a plain run is as with plain memory. With `thread.older(1)` only its own thread has it. A `sync` before an access can go out by itself, by the last of its `older` steps, and the thread then waits.
- `later` and `late` put off loads and stores, as on `arm`.

### How it was checked

There was no real POWER machine to compare with.

- The processor alone has the same outcomes as an earlier model of ours, on 11 programs with HotSpot's volatile accesses, a chain of three threads and about 3,900 random programs. That model was compared with herd7 and with published results from real machines.
- Through the JVM: 30 small programs of two threads, in all orders of their accesses and of what reaches whom. What to expect was worked out from HotSpot's barriers beforehand. The JDK's own code isn't varied.

## 32 bits

For how to get such a machine and what else differs, see [the JVM on 32 bits](jvm.md#32-bits). The processor follows
the memory:

| `memory=` with 32 bits | Processor | `os.arch` |
|---|---|---|
| `plain`, `x86`, `views` | 32-bit x86 | `i386` |
| `arm` and its variants | ARMv8, running 32-bit code | `arm` |
| `armv7` and its variants | ARMv7, always 32 bits | `arm` |

`power` with 32 bits is refused with an error: HotSpot has no such port.

### Barriers on 32-bit ARM

Where the 64-bit port has loads and stores that acquire and release, HotSpot's 32-bit ARM port uses plain ones and a
full barrier, `dmb`.

| Java | 32-bit ARM |
|---|---|
| volatile or acquiring load | `dmb` after |
| volatile store | `dmb` before and after |
| releasing store | `dmb` before; interpreted, before and after |
| `compareAndSet` | `dmb`, a loop of a load-exclusive and a store-exclusive, `dmb` |
| `weakCompareAndSet` of any mode | the same: it never fails for no reason |
| fences | `dmb`; between stores only, `dmb st` |
| end of a constructor with `final` fields | JDK 21: `dmb` compiled, `dmb st` interpreted; JDK 25: `dmb st` compiled, nothing interpreted ([JDK-8333957](https://bugs.openjdk.org/browse/JDK-8333957)) |
| monitor | `dmb` behind taking, and before and behind leaving |
| one that the thread has already | taking it: nothing on JDK 21, `dmb` on 25; leaving it: nothing |

- So a volatile store and then a plain load of another place stay in order in compiled code too, unlike on 64-bit `arm`.
- On `armv7` a store can reach one thread before another, as on `power`, with the same steps (`reach`, `older`,
  `later`, `late`). So two threads can disagree about the order of two stores by two others, unless there is a `dmb`
  between their loads. ARMv8 processors don't do that, also when they run 32-bit code.
- `dmb st` keeps stores behind earlier stores and lets loads pass. On `armv7` the thread's later stores wait until
  its earlier ones have reached all threads; loads go on.

### How it was checked

- The two halves of a `long`: all orders of two threads, one that stores and one that loads, on `plain`, `x86`,
  `views` and `arm`.
- The barriers are read in the port's source, for JDK 21 and 25, and for 21 also in the code that C2 makes. No ARM
  processor took part.
- The `armv7` processor alone: 374 small programs of two to four threads, named ones and random ones, have the same
  outcomes as herd7 gives with its model of ARMv7, `arm.cat`. Seven more were too large for us to run.
- 32-bit ARM through the JVM: no real machine was compared. 20 small programs of two threads were run in all orders, compiled and
  interpreted, on `arm` with 32 bits and on `armv7`. What to expect was worked out from the barriers beforehand.

## Settling

`views` keeps every older value, and each store with an ordering carries a copy of its thread's view, so a long run
gets slow and large. The memory leaves nothing out by itself. `machine.settle()`, the step `settle 0`, puts all the
machine's stores in memory and lets all its threads see them. That is one of the ways the run could have gone; older
values from before it cannot be seen any more. On `x86` it empties the store buffers; on `arm` what was put off is done
first, and on `power` everything on its way arrives. `world.can()` does not list it.

A JVM that a program starts itself does its whole start within the run, and on `views` that alone keeps about 4 GB. Settle
now and then while it goes on, as after each `world.run(most=100_000)`, and it is about 300 MB.

## In order for a while

`machine.in_order()` has each load and store happen at once and for all threads, whatever the machine's memory is, until
`machine.in_order(False)`. In Java: `machine.inOrder(true)`. The steps are `order m/p/plain` and `order m/p/own`; each begins by
settling.

- Every processor here allows that one order, so what happens can happen on a real machine. What is left out are all the
  others: no store waits, no old value is seen, nothing is put off.
- The machine stays what it is: `os.arch`, the JVM's code for the processor and the barriers that its compiler leaves out are the same.
- It is for a part of a run that isn't under test, and much quicker on `arm`, `views` and above all `power`. A fault in that part
  that needs another order can't show. `machine.quick()` does it [together with other things](../../guides/tests.md#go-quickly-to-the-part-under-test).
- It is for the whole process. Two threads with different rules at the same time would be a machine that nobody has.

## Other effects on memory

- A [collection](jvm.md#references-finalizers-and-garbage-collection) needs all stores in memory, and all threads
  have then seen them.
- A store to a [mapped file](files.md#mapped-files) is in the file with the step in which it reaches memory.
- [Compiled code](compiler.md) loads and stores through the memory model, so its reorderings add to the processor's.

## Not modelled, or simpler

Our `views` model, and with it `jam`, cannot reproduce some things that a processor may do:

- a load that sees a store made later in the run (load buffering);
- two stores to one cell taking another order than the one they were made in;
- two threads that each load all eight bytes of a cell disagreeing about which half was stored first (stores to a cell
  have one order, which a load over several of them sees: a simplification);
- a weak compare-and-swap failing for no reason (`jam` can).

`views` is also too weak in two places: a load whose address was made from an earlier load by a number, such as an array
index, can see an older value here, and on AArch64 it cannot. `arm` does not show this. After `VarHandle.acquireFence` or
`loadLoadFence` alone, who sees a plain store of this thread may still not see what this one had read before it. The rules
of C11, which Java's fences name, allow that, and AArch64 doesn't do it.

Our `arm` model cannot reproduce some things that a processor or HotSpot may do:

- a compare-and-swap that fails, in a thread that has gone on without it, by a value that came after a later store of
  that thread was seen. The two must be only a barrier for stores apart, and the compare-and-swap a plain or a release
  one on a processor with atomic instructions;
- a load that takes the new value of its thread's own compare-and-swap before that has loaded the old one;
- a system call going ahead while the thread has something put off.

Our `power` model cannot reproduce:

- a compare-and-swap that is put off: it is done whole;
- a system call, or a thread's end, while a store that the thread made or saw is not everywhere yet;
- bytes from the kernel that some threads have before others.

It also allows a little more than the processor: an `isync` waits only for the load or compare-and-swap before it, not
for every earlier branch. And it is slow where one place is stored to very often without a barrier.

With the image of an x86 JDK, the JDK's platform constants (such as `UnixConstants`) stay those of x86 on an ARM
memory; an ARM JDK can be given with `jdk=`.

In the code: `src/memory/mod.rs`, `src/memory/arm.rs`, `src/memory/power.rs`, `src/memory/hotspot.rs`, `src/jvm/slots.rs`.
