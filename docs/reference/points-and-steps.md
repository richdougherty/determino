# Points and steps

A **point** is a place where a thread stops, before it does what is there. A **step** is one thing that can happen in a world.

## Points

`thread.until(...)`, `world.run(until=...)` and the debugger's `until`, `break` and `go` take these.

| Written | The thread is about to do |
|---|---|
| `"Till.pay"` | the first instruction of a method |
| `"Till.pay(I)V"`, by `determino.method` | the same, of one of several methods of that name |
| `"Till.pay:6"` or `"Till:6"` | the first instruction of a source line |
| `"Till.pay@16"` | the instruction 16 bytes into the method, as `javap -c` counts |
| `"load Till.balance"`, `"store Till.balance"` | a load or a store of a field, of any object |
| `"load int[]"` | a load of an element of such an array |
| `"lock Queue"`, `"unlock Queue"`, `"wait Queue"`, `"notify Queue"` | a step on the monitor of an object of that class |
| `"new Node"`, `"new Node[]"` | the making of an object or an array |

Other kinds of step on a place: `swap` (compare and set, and other atomic updates), `try lock`, `woken`, `again`, `try again`. `determino.place("Till.balance")` without a kind means any of them.

And for a run of all:

| Written | |
|---|---|
| `"begins worker"`, `"begins"` | the very beginning of a thread of that name, or of any |
| `"ends"` | a thread is gone |
| `"says ready"` | a machine has just written these words to its console; of one machine: `machine.says("ready")` |
| `determino.text("write fd 4")` | a step whose description, `thread.stands`, has these words |

Classes are named with their package or without it, nested ones as `Outer$Inner`. A dictionary gives threads points of their own: `world.run(until={ann: "Till.pay:6", bob: "ends"})`.

## Steps

`world.can()` lists what can happen next, and `world.step(...)` does one. Those marked with \* can happen at any time and aren't listed. `m` is the number of a machine, `p` of a process, `t` of a thread.

| Step | |
|---|---|
| `m/p/t` | the thread does what it stands before |
| `fail m/p/t` \* | what it stands before fails: a call, a new object, the start of a thread |
| `overlook m/p/t` \* | on JDK 21: it notifies a thread that wakes by itself at that moment and takes no note of it, so the notice is lost |
| **Memory** | |
| `drain m/p/t` | the thread's oldest waiting store reaches memory |
| `older m/p/t/n` | its load gets a value `n` stores older than the newest |
| `later m/p/t` | on ARM and POWER: it goes on without this load or store |
| `late m/p/t/n/way` | what it put off as number `n` is done now |
| `high m/p/t` | on [32 bits](emulated/jvm.md#32-bits): of a plain `long` or `double`, it loads or stores the high half first |
| `reach m/p/n/t` | on POWER and `armv7`: store or barrier `n` reaches thread `t` |
| `settle m` \* | all stores are in memory, and all threads have seen them |
| `order m/p/plain` \* | from now on each load and store of a process happens at once for all its threads. `order m/p/own`: as its processor does them again |
| **Network** | |
| `arrive m/s/n` | `n` bytes that socket `s` of machine `m` has sent arrive; 0: all of them |
| `reset m/s` | the other end's reset arrives at this socket |
| `shut m/p/t` | on Linux: half of the close of a listener that the thread stands before. A connection made between this and the close itself is ended before it is reset |
| `give-up m/s` | the kernel stops trying to reach the other end |
| `deliver n`, `lose n`, `twice n` | datagram `n` arrives, is lost, arrives and will do so again |
| `cut a/b`, `mend a/b` \* | nothing gets from machine `a` to `b` any more; it does again |
| **Disk** | |
| `partly m/p/t/n` \* | on Linux: the thread does the next `n` bytes of the read or write of a file that it stands before, and stays [in the middle of it](emulated/files.md#in-the-middle-of-a-write) |
| `send m/n`, `page m/n/p`, `commit m`, `written m/n` | the disk does something that waits: see [files](emulated/files.md) |
| `room m/n` \* | on Linux: the disk is full but for `n` pages of 4096 bytes; -1: there is always room again |
| `refuse m/n/p` \* | on ext4: the drive will not write page `p` of file `n` the next time it gets it |
| `tear m/n/p/from/to` \* | on ext4: the drive has written page `p` of file `n` from one byte to the other, and [not the rest yet](emulated/files.md#a-page-that-is-half-written) |
| `kill m/p` \* | the process of this number ends, and its program has no say in it: what it had open is closed, and its locks are let go |
| `signal m/p/n` \* | the process gets this signal: 15 is `SIGTERM`, for which a JVM runs its shutdown hooks. Not on Windows |
| `power m` \* | the power fails, and the machine starts again |
| **Time** | |
| `tick m/ns` \* | so many nanoseconds go by on one machine |
| `set m/ns` \* | its wall clock is put forward by so much, or back |
| `slew m/n` \* | its clocks go `n` billionths faster, or slower |
| `early m/p/t` | on Windows: a timed wait is over a little before its time |
| **Garbage collection** | with `gc=True` |
| `collect m/p`, `collect m/p/soft` | a collection; with `soft` it lets go of soft references too |
| `keep m/p/object`, `first m/p/reference`, `forget m/p/t/frame/local` \* | what the next one leaves, tells of first, or may take |
| **Compiler** | |
| `compile m/p/method/at/number` \* | code is made of a method, with these choices |
| `quick m/p/method/at` \* | the quick compiler C1 makes code of it |
| `over m/p/t`, `discard m/p/method` \* | a thread goes over to a loop's compiled code; the code is thrown away |
| `intrinsic m/p/NAME/element`, or at its end `/word`, `/whole`, `/off` \* | one of [HotSpot's intrinsics](emulated/compiler.md#hotspots-intrinsics), or `all`, is done so, or off, from the next call |

Most of them have a method in the [Python API](python.md) that is easier to use.
