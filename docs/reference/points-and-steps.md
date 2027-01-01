# Points and steps

A **point** is a place where a thread stops before doing what is there. A **step** is one thing that can happen in a world.

## Points

`thread.until(...)`, `world.run(until=...)`, and the debugger's `until`, `break`, and `continue` take these points.

| Written | The thread is about to do |
|---|---|
| `"Till.pay"` | the first instruction of a method |
| `"Till.pay(I)V"`, by `determino.method` | the same, for one of several methods with that name |
| `"Till.pay:6"` or `"Till:6"` | the first instruction of a source line |
| `"Till.pay@16"` | the instruction 16 bytes into the method, as `javap -c` counts |
| `"load Till.balance"`, `"store Till.balance"` | a load or store of a field on any object |
| `"changes Till.balance"` | a store or swap that gives a field a different value from the one it has. A store of the same value does not count |
| `"load int[]"` | a load of an element of such an array |
| `"lock Queue"`, `"unlock Queue"`, `"wait Queue"`, `"notify Queue"` | a step on the monitor of an object of that class. `lock` is before a thread enters the monitor, whether or not another thread holds it |
| `"new Node"`, `"new Node[]"` | the allocation of an object or an array |
| `"java.sql.Connection.commit"` | the first instruction of whatever implements a method of an interface: every driver's `commit`, and a proxy's |
| `"ArrayList.add from Till.pay"`, by `determino.method(..., called_from=...)` | the first instruction of a method, only when the second method called it |
| `"returns Till.pay"` | a return from a method. The value that it returns is the last of `thread.calls[0].operands` |
| `"changes file"`, `"changes file /data/"` | before a system call that changes a file: a write, sync, resize, creation, rename, link, or removal. With a path, only files whose path begins with it. `thread.file_syscall` says what the call does. In Python, also `changes_file("/data/")` |
| `"dead local"`, `"dead local Page"` | a step where a real JVM could collect garbage while the thread has an object, or one of this class or a subclass, only in a local variable that [nothing reads again](../guides/native-memory.md#free-memory-while-a-method-still-uses-it) |
| `"stack depth 500"` | the first instruction of a method when the thread has at least 500 calls on its stack, for example to stop in a recursion before it overflows |
| `"allocates memory"`, `"frees memory"`, `"uses memory"` | before an allocation, a free, or an access of [off-heap memory](../guides/native-memory.md#list-blocks-and-stop-at-them). With a number: an allocation of that size, or the block at that address |
| `"reads socket"`, `"writes socket 7000"` | before a thread reads from a TCP connection or writes to one: any connection, or one that has this port at either end. In Python also `reads_socket(7000)` and `writes_socket()` |
| `"throws"`, `"throws IllegalStateException"` | a `throw` of any exception, or of one of that class or of a subclass. The exception is the last of `thread.calls[0].operands` |

Other step kinds at a place are `swap` (compare-and-set and other atomic updates), `try lock` (the first attempt to enter a monitor, with no second stop if the thread must then wait), `woken`, `again`, and `try again`. Both `"place Till.balance"` and `determino.place("Till.balance")` (without a kind) match any of them.

And for a run of all:

| Written | |
|---|---|
| `"blocked"`, `"blocked on Till"` | a thread blocks and cannot continue on its own: it waits for a lock, a notification, another thread, a system call, or a time. With a class, only a wait for a monitor or a lock of that class, such as `ReentrantLock` |
| `"begins worker"`, `"begins"` | the very beginning of a thread with that name, or of any thread |
| `"parks"`, `"unparks worker"` | before `LockSupport.park`, or before `LockSupport.unpark` of the named thread (or any thread). Includes parks and unparks from `java.util.concurrent` |
| `"starts worker"`, `"interrupts worker"` | before `Thread.start` or `Thread.interrupt` of the named thread (or any thread) |
| `"ends"` | a thread has ended |
| `"outputs ready"`, `"machine 1 outputs ready"` | after any machine, or the numbered machine, writes the given text to its console. Also `machine.outputs("ready")` |
| `"text write fd 4"` | a step whose description (`thread.next_step`) contains the given text |

Quote text using Java string escapes if it starts or ends with a space or contains a line break, for example `"outputs \"total:\\n\""`.

Name classes with or without their package, and nested classes as `Outer$Inner`. Use a dictionary to give threads their own points: `world.run(until={ann: "Till.pay:6", bob: "ends"})`.

## Steps

`world.possible_steps()` lists what can happen next, and `world.step(...)` executes one step. Steps marked with \* can happen at any time and are not listed. `m` is a machine number, `p` is a process number, and `t` is a thread number.

| Step | |
|---|---|
| `m/p/t` | the thread does what it stands before |
| `fail m/p/t` \* | what the thread stands before fails: a call, a new object, or the start of a thread |
| `fail m/p/t/ERROR` \* | the system call that the thread stands before fails with this error, such as `EIO`, and has no effect: see [the guide](../guides/failures.md#fail-reads-writes-and-other-system-calls) |
| `delay m/p/t/n` \* | the system call that the thread is about to make takes `n` nanoseconds and takes effect when they elapse; `0` cancels the delay |
| `short m/p/t/n` \* | the read or write that the thread stands before transfers only `n` bytes |
| `overlook m/p/t` \* | on JDK 21: the thread notifies another thread that wakes up by itself at that moment and takes no note of it, so the notice is lost |
| **Memory** | |
| `drain m/p/t` | the thread's oldest waiting store reaches memory |
| `older m/p/t/n` | the thread's load reads a value `n` stores older than the newest |
| `later m/p/t` | on ARM and POWER: the thread continues without executing this load or store; on x86 with OpenJ9: without having left this monitor |
| `late m/p/t/n/way` | the operation put off as number `n` is done now |
| `high m/p/t` | on [32 bits](emulated/jvm.md#32-bits): for a plain `long` or `double`, the thread loads or stores the high half first |
| `element m/p/t/n` | in a [vector instruction](emulated/compiler.md#vector-instructions), the thread loads or stores element `n` next instead of the lowest one left |
| `reach m/p/n/t` | on POWER and `armv7`: store or barrier `n` reaches thread `t` |
| `settle m` \* | all stores reach memory, and all threads see them |
| `order m/p/plain` \* | from now on, each load and store of a process happens at once for all its threads. `order m/p/own`: each load and store happens as its processor does them again |
| **Network** | |
| `arrive m/s/n` | `n` bytes sent by socket `s` on machine `m` arrive; 0 arrives all of them |
| `reset m/s` | the other end's reset arrives at socket `s` |
| `shut m/p/t` | on Linux: half of the close of a listener that the thread stands before. A connection made between this step and the close itself ends before it is reset |
| `give-up m/s` | the kernel stops trying to reach the other end |
| `deliver n`, `lose n`, `twice n` | datagram `n` arrives, is lost, or arrives and will arrive again |
| `damage n` \* | datagram `n` arrives with a [wrong checksum](emulated/network.md#damaged-datagrams), on Linux |
| `cut a/b`, `mend a/b` \* | nothing gets from machine `a` to `b`; `mend` allows traffic again |
| `latency a/b/n` \* | what machine `a` sends to `b` from now on takes `n` nanoseconds; 0 removes the latency |
| `bandwidth a/b/n` \* | the link from machine `a` to `b` carries `n` bytes per second from now on; 0 removes the limit |
| **Disk** | |
| `partly m/p/t/n` \* | on Linux: the thread performs the next `n` bytes of the file read or write it stands before, and stays [in the middle of it](emulated/files.md#in-the-middle-of-a-write) |
| `send m/n`, `page m/n/p`, `commit m`, `written m/n` | the disk performs a waiting operation: see [files](emulated/files.md) |
| `disk-latency m/n` \* | from now on, each call that [waits for the drive](emulated/files.md#time-on-the-disk) takes `n` nanoseconds; 0 removes the latency |
| `disk-bandwidth m/n` \* | from now on, the drive writes `n` [bytes per second](emulated/files.md#time-on-the-disk) for these calls; 0 removes the limit |
| `open-files m/n` \* | each process of the machine can have at most `n` [files and sockets open](emulated/files.md#a-limit-on-open-files); -1 restores the usual 1024 |
| `native-memory m/n` \* | how [wrong uses of off-heap memory](../guides/native-memory.md) are handled: the sum of 1 (report and continue), 2 (reuse freed addresses), and 4 (detect uninitialized reads) |
| `disk-space m/n` \* | the disk is full except for `n` pages of 4096 bytes; -1 restores free space |
| `refuse m/n/p` \* | on ext4: the drive refuses to write page `p` of file `n` the next time it receives it |
| `evict m/n/p` \* | On ext4: drops the kernel's cached copy of page `p` of file `n` after the drive refused it; programs then read [what the drive has](emulated/files.md#a-drive-that-refuses-a-page) |
| `tear m/n/p/from/to` \* | on ext4: the drive writes page `p` of file `n` from byte `from` to byte `to`, and [not the rest yet](emulated/files.md#a-page-that-is-half-written) |
| `rot m/n/byte/bit` \* | one bit (0 to 7) of a byte of file `n` [flips on the drive](emulated/files.md#a-bit-that-flips-on-the-drive), though no program wrote it. Not on btrfs and APFS |
| `kill m/p` \* | process `p` ends, and its program has no say in it: what it had open is closed, and its locks are released |
| `signal m/p/n` \* | the process receives signal `n`: 15 is `SIGTERM`, for which a JVM runs its shutdown hooks. Not on Windows |
| `power m` \* | the power fails, and the machine starts again |
| **Time** | |
| `tick m/ns` \* | `ns` nanoseconds pass on machine `m` |
| `set m/ns` \* | the machine's wall clock moves forward or back by `ns` nanoseconds |
| `processors m/n` \* | the machine's programs see `n` processors from now on |
| `early m/p/t` | on Windows: a timed wait ends a little before its time |
| `wake m/p/t` \* | the thread's `park` or `Object.wait` ends for no reason, as Java allows |
| **Garbage collection** | with `gc=True` |
| `collect m/p`, `collect m/p/soft` | run a garbage collection; `soft` also lets go of soft references |
| `keep m/p/object`, `first m/p/reference`, `forget m/p/t/frame/local` \* | control what the next collection leaves, reports first, or may take |
| **Compiler** | |
| `compile m/p/method/at/number` \* | compile a method with these choices |
| `quick m/p/method/at` \* | the quick compiler C1 compiles the method |
| `over m/p/t`, `discard m/p/method` \* | a thread switches to a loop's compiled code; the compiled code is discarded |
| `intrinsic m/p/NAME/element`, or at its end `/word`, `/whole`, `/vector`, `/compiled` (OpenJ9), `/off` \* | one of [HotSpot's intrinsics](emulated/compiler.md#hotspots-intrinsics), or `all`, uses that mode or is turned off from the next call |

Most of these steps have an easier-to-use method in the [Python API](python.md).
