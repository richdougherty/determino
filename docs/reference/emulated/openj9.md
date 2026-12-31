# OpenJ9

To run a machine on OpenJ9 (the JVM in IBM Semeru), set `jvm="openj9"` in `world.java(...)` (`.jvm("openj9")` in Java, `--jvm openj9` in the debugger, or `jvm:openj9` in the Rust program). Without this setting, the JVM is HotSpot. One world can hold machines of both kinds; all JVMs in one machine are of the same kind. It requires 64-bit Linux with JDK 21 or 25, or a Semeru JDK 17; anything else is refused.

This implementation was compared with Semeru 17.0.21, 21.0.13 and 25.0.5 (OpenJ9 0.63).

## Its class library

OpenJ9 comes with its own versions of some JDK classes, such as `Thread`, `Class` and `Throwable`. The JDK you provide decides which ones the program sees:

- **An IBM Semeru JDK** (`jdk="jdk-21-semeru", jvm="openj9"`): OpenJ9's own classes, as in production. Messages, line numbers in stack traces, reflection and the management beans are those of a Semeru. Such a JDK runs on OpenJ9 only.
- **Any other JDK:** HotSpot's classes, with OpenJ9's behaviour underneath them. Use this when no Semeru is at hand. The rules for threads, monitors, memory and references are the same.

Of the test programs, about 80 print on each Semeru exactly what they print on the real JVM. A dozen others depend on the computer they run on, or show a difference listed under [Not built](#not-built).

On Semeru 17 the class `Thread` is OpenJ9's own, without virtual threads. The memory models, the compiler and the intrinsics are those of OpenJ9 21. [JDK 17](jvm.md#jdk-17) lists what differs for both JVMs.

## Differences from HotSpot

| | OpenJ9 | HotSpot |
|---|---|---|
| Thread exiting a monitor | Wakes one waiting thread, and any thread may acquire it first. | Same on 21. |
| Virtual threads on 25 | Wait for a monitor and on it separately from platform threads. A `notify` selects the newest virtual thread that is not interrupted, and a platform thread only if there is none. When a monitor is free, all virtual threads waiting for it are woken, and any may acquire it. | The thread that has waited longest goes next, of either kind. |
| `wait` | Ends on a notification, an interrupt, or its timeout. | Can also end on a wakeup meant for something else. |
| References and finalizers | One thread ("Finalizer thread") handles all references first, then one finalizer. While a finalizer waits, no reference enters its queue and no `Cleaner` acts. | Two threads that do not block each other. |
| `ReferenceQueue` | Returns the oldest first. | Returns the newest first. |
| `ReferenceQueue.remove()` | Can return `null` when two threads wait (the [`openj9-remove-null`](quirks.md) quirk, enabled by default). | Waits until there is one. |
| Interrupts and `LockSupport.park` | An interrupt wakes a parked thread, but leaves no permit. After `Thread.interrupted()` has cleared it, the next `park` waits. Virtual threads that park without their carrier behave as on HotSpot, by the JDK's own code. | An interrupt also gives the permit, so the next `park` returns at once. |
| `LockSupport.parkUntil` with a time that has passed | Leaves the permit. | Takes the permit. |
| What was null, in a `NullPointerException` | Classes have their full names, and a chain such as `a.next.next` is told in full. A local that was assigned is `<local1>`, and a calculated index is `...`. Reading a field of `this` or of a static method's first parameter has no message. An exception of this class that the program throws has a message too. | See [Null-pointer messages](jvm.md#null-pointer-messages). |
| Null `MethodHandle` or `VarHandle` | The error comes from the JDK's class `Invokers`, which is in the stack trace. | The error comes from the call. |
| Exception messages | "divide by zero", "Array index out of range: 3", "A incompatible with B", and none for a monitor that is not held. An `ArrayIndexOutOfBoundsException` from [compiled code](compiler.md), or from a `System.arraycopy` that compiled code calls, has no message. | |
| A failed initializer | Later errors have the first error as their cause. | Later errors have a new error that refers to it. |
| Stack traces | All frames. | At most 1,024 frames. |
| Class file and verifier errors | Their first line has OpenJ9's number and text, such as `JVMVRFY012 stack shape inconsistent`, with the class, method and position. A class with an unknown instruction, or one that names a missing local variable or jump target, fails already in `defineClass`. | |
| An `UnsatisfiedLinkError` of a native method | Its stack trace begins at the caller. | It begins at the native method. |
| References that only the object of a finalizer leads to | A weak or soft one is cleared in the same collection and is never queued. | They keep their object until the next collection. |
| A stack overflow inside `ReentrantLock` and similar JDK classes | Thrown where it happens. | Some methods get extra stack to finish first. |
| `NaN` results of calculations | The bits of the operand are kept as OpenJ9 keeps them. | |
| Memory pools and collectors in the management beans | Those of the garbage collection policy, chosen with `-Xgcpolicy:`: `gencon` (the default), `optthruput`, `optavgpause`, `balanced`, `metronome` or `nogc`. One `System.gc()` counts as two collections. | Those of the chosen [collector](jvm.md), such as `-XX:+UseG1GC`. |
| `-Xmn` | Half of the nursery is for objects that survive a collection, so with `-Xmn4m` or `-Xmns4m` the heap is collected after 2 MB of new objects. A real nursery then shifts this split and, with `-Xmns`, grows; here, the size stays. `-Xmnx` alone, `-XX:NewSize=`, and `-XX:MaxNewSize=` have no effect. The policy `balanced` heeds only `-Xmns`, and counts all of it. `optthruput` and `optavgpause` have no nursery. | See [Garbage collection](jvm.md#references-finalizers-and-garbage-collection). |
| Notifications of collections and thresholds | Usage thresholds are compared only as a collection begins and ends. A notification is sent when the usage crosses the threshold, not at every collection above it. The causes are OpenJ9's, such as `Java code has requested a System.gc()`. On a Semeru JDK they come from the thread `MemoryMXBean notification dispatcher`, which starts with the first listener. | Usage thresholds are also compared when they are set. A collection usage threshold notifies at every collection that leaves more than it. |
| Hash codes | Can be below 0. | Never below 0. |
| `Class.getField` and `getFields` on a Semeru JDK | The fields of all superclasses come before those of interfaces. | A class's interfaces come before its superclass. |
| Methods and constructors via reflection | In class file order. | In a different order. |
| Thread IDs | `main` is 2; the next is 24. | `main` is 1. |
| Objects | 4 bytes, the class pointer, come before the fields. The word for the monitor is a field of 4 bytes that the JVM adds. A field has 4 or 8 bytes, also a `boolean` or `byte`: first those of 8, then references, then the others. An object has at least 16 bytes. | A header of 12 bytes, then fields of their own size. |
| Objects without a word for a monitor | Arrays, `String`, `MethodType`, `MethodHandle` and `Hashtable$Entry`: their monitors are in a table. | None. |
| `@Contended` | Only on a class. Its fields then have cache lines of their own (64 bytes; 128 on POWER, 256 on s390x). | Also on a field; 128 bytes on each side. |
| Array elements | Begin after 8 bytes. With `-Xgcpolicy:balanced` they begin after 16, and `Unsafe.arrayBaseOffset` is 0. | Begin after 16 bytes. |
| `java.vm.name` and others | Eclipse OpenJ9 VM | |

## Its compiler

A script compiles a method as it does [with HotSpot](compiler.md#choices): `machine.compile("Main.run")`, with the same kinds of choices. OpenJ9 has one compiler, so `compile_quickly` is refused.

OpenJ9's compiler has a method as a list of statements. An access is made where the program has it unless one of the rules below moves it or leaves it out. Each is a choice of the compile.

Loads and stores:

- Stores keep their order.
- A load is made where its value is first needed. It can come after later plain loads, and after later plain stores to other fields.
- A load can take the value of an earlier load or store of the same place.
- Two loads of one volatile field can be one if only plain loads and stores are between them. The second then has the value of the first.
- A volatile load whose value nobody takes is not made.
- A store is left out if the next store to the same place follows it in straight code, or if it changes nothing. A store of a new object's constructor is no exception.

A call, a monitor's entry or exit, a fence and any access that is not plain stop all of these. A store is also not left out past a check that can throw, a new object or a branch.

At its hot level OpenJ9's compiler also leaves out a store that is written over behind a `VarHandle` fence. The compiler here has no levels, so this is the [`openj9-store-over-fence`](quirks.md) quirk, which is off unless you switch it on.

Loops:

- A load that is the same in every turn can be made once, ahead of the loop.
- The stores of a loop to one field can be one store behind the loop. None goes ahead of the loop.
- A loop can test once ahead of its first turn and then at the end of each turn.
- Two or three turns can become one, each with its test. Groups of 2, 4 or 8 turns can have one test, with a loop for the turns left over.
- A counted loop can be without a poll.
- Such a loop over arrays can become vector instructions. See [Vector loops](#vector-loops).

Calls, objects and monitors:

- A call's method can be taken in, up to 30 calls deep. A virtual call's method is taken in if the compiler's table of classes has one method for it. A class counts once its initialization has begun, or once an array of it was made. One that was only loaded doesn't, and an abstract class that overrides a method does. If an object of another class arrives later, the rest of the method runs interpreted, where OpenJ9 makes a call. Otherwise a script names the class, as in `receiver="DirectByteBuffer"`, and objects of other classes get a call. The methods of a `ByteBuffer` are then [inlined down to the access](compiler.md#buffers-and-memory-segments).
- With `recursion=1`, a method that calls itself is inlined in itself up to twice, the second time within the first. HotSpot's C2 stops after the first.
- With `recursion=1`, a method whose last act is to call itself becomes a loop. Its turns have one frame between them, so stack traces are shorter and a deep recursion does not overflow the stack. The call has to be followed directly by the return of its result. This leaves out methods that are `synchronized`, have an exception handler, or return a `boolean`, `byte`, `short` or `char`, and `return done ? x : f(n - 1);`. Simpler than the real JVM: OpenJ9 can also make a loop of `return n + f(n - 1);`.
- How large a method may be to be inlined depends on how often the call ran in OpenJ9, with no size that is always too large. So a script decides, as with [HotSpot](compiler.md).
- A new object that never leaves its method can go without its monitor, and accesses to its fields are plain. The same goes for the monitor of an array with a constant length. See [Monitors of local objects](#monitors-of-local-objects).
- Two regions of one monitor can be one, and a region inside another of the same monitor can go. See [Joined regions](#joined-regions).
- A static final field of an initialized class is a constant, except those of `System`.

`VarHandle`, `Unsafe` and the atomic classes (a `VarHandle` in a `static final` field):

- `get` and `set` of a plain field or an array element are the field's or element's own access, and the rules above apply to them.
- `getVolatile` and `setVolatile` of a volatile field are the field's own access too.
- Plain accesses by `Unsafe`, and `get` and `set` of a static or a volatile field, depend on what the compiler knows of the place. See [Plain accesses by `Unsafe`](#plain-accesses-by-unsafe).
- Loads move past `Object.getClass`, `Class.isInstance`, `isArray` and `isPrimitive`, the conversions between a floating-point number and its bits, and `Math.sin`, `sqrt`, `log`, and the like, and out of loops with them. Calls of `System.nanoTime` and `System.currentTimeMillis` hold all loads, unlike in [HotSpot's C2](compiler.md#what-it-does). Real Semeru 21 and 25 were seen to do both.
- A call through a `MethodHandle` in a `static final` field is [inlined](compiler.md#what-it-does) down to the method or field behind it, as with HotSpot.
- Every other access mode, and the same methods of `Unsafe`, are an instruction that no plain load or store crosses. Two loads of one place with the same mode, such as two `getOpaque`, can be one if only plain loads and stores are between them, and a load whose value nobody takes is not made. HotSpot's C2 does neither for these.
- A compare-and-set of an `int`, a `long` or a reference is an instruction, and so are `getAndAdd` and `getAndSet` of an `int` or a `long`. All other atomic updates are loops of the JDK's Java code, which stay calls.
- A call that ignores the result of an access that has one, such as `X.getAndAdd(this, 1);`, stays a call.

Compiled code is never left for the interpreter at a branch. A null reference or a wrong index throws in the compiled code. On a `-mixed` memory a compiled method has the compiler's instructions for the processor.

### Vector loops

With the choices `loop` (a group of 2, 4 or 8 turns), `poll=1` and `vector=1`, a loop over arrays uses instructions of 16 bytes: 4 elements of an `int` array, 2 of a `long` array. The order differs from C2's:

- Each statement of the loop becomes one instruction for as many turns as fill it. The instructions follow the order of the statements, then come the next turns.
- After `for (...) { a[i] = 1; b[i] = 1; }` another thread can therefore see `a[1]` before `b[0]`, but not `a[4]` before `b[3]`. Real Semeru 21 and 25 showed the first in thousands of cases on x86.
- Inside an instruction the elements are [separate accesses](compiler.md#vector-instructions) in any order.

The whole loop has to fit, or none of it uses vectors:

- The arrays are in local variables, the index goes up by one, and all elements have the same size. They are numbers, not references.
- The loop only loads and stores elements and calculates with them: `+`, `-` and `*`, `&`, `|` and `^` for whole numbers, and `/` for `float` and `double`. On `s390x` there is no `*` for `long`. The index itself is only an index.
- No turn needs a result of an earlier one. `a[i] = a[i + 1]` is fine, `a[i] = a[i - 1]` is not.

Before each group the code checks that the arrays are long enough and that arrays the loop stores to are not the same object. If a check fails, the turns run one by one.

### Monitors of local objects

A local object, such as a `StringBuffer` that a method makes and throws away, needs no monitor, but OpenJ9 keeps it more often than HotSpot does. Its compiled code has checks at certain places, and an object that is in use at such a check keeps its monitor.

The check comes after a call that is not inlined, after a monitor's enter, and at the end of a loop's turn, if an inlined method can run before the next of these. In use there are the locals of the compiled method, the objects that its own `synchronized` blocks have locked, and the arguments of the inlined methods that the check is in.

| In one method | The monitor is |
|---|---|
| `var c = new Counter(); c.add(1); return c.n;` with a synchronized `add` | left out |
| `c.add(1); c.add(2);` | taken: the second `add` is inlined after the first one's enter |
| `synchronized (o) { … }`, then a call that is inlined, a constructor included | taken |
| The same, then a call that is not inlined | left out |
| `synchronized (o) { … }` around a call that is not inlined | left out |
| An object that each turn of a loop makes and locks | taken; an array's monitor is left out, as it has no constructor to inline |
| An array with a length that is not constant, or with more than 2416 bytes and an index that is not constant | taken |
| An object that one inlined method makes, locks and is done with | left out |

This was read in OpenJ9 0.63.1's sources and compared with what the compiler of Semeru 21.0.13 and 25.0.5 leaves of 25 methods. OpenJ9 leaves monitors out only from its level `hot` on. Simpler than the real JVM: an object that is stored in a local array keeps its monitor.

### Plain accesses by `Unsafe`

`getInt`, `putLong` and the other plain methods of `Unsafe` are single instructions. Libraries with their own buffers use them. Which other accesses can move past one, or be joined or left out across it, depends on the place:

| The access is to | What it counts as |
|---|---|
| A plain field with 4 or 8 bytes, at a constant offset in an object whose class is known | The field's own access |
| An array whose type is known, at any offset, but for a load of 1 or 2 bytes | An access to an element of such an array, also if it has another size |
| An address outside the heap, as in `getInt(address)` | A place of its own, which no field or array element shares |
| Anything else: a static or a volatile field, an object of unknown class such as an `Object` parameter, a load of 1 or 2 bytes | Any place |

A class is known from the declared type of a parameter or a field, from `new`, or from a constant.

- A plain load can be made after a later store to a different kind of place, for example a load of a field after `putInt(address, 1)`. This holds in both directions.
- A store that is written over can be left out, also if a store to another kind of place is in between.
- A load of any place stays before every later store. Other plain loads can move past it.
- A store to any place stays in order with every other access.
- A load at the head of a loop can be made once, ahead of the loop.

An access that is not at a multiple of its size is made in parts, as in the interpreter. Each part is as large as the address allows, and other threads can see the parts in any order.

HotSpot's C2 has [other rules](compiler.md#plain-accesses-by-unsafe).

### Joined regions

If a thread leaves a monitor and then enters it again, the compiler can keep the monitor in between. The second enter then has no locked instruction and no barrier. A racy reader can observe this: on `x86`, a store from the first region can still be waiting in the store buffer when the second region loads.

| Between or around the regions | Joined |
|---|---|
| Both regions are synchronized methods that were taken in | Yes |
| One of the regions is a `synchronized` block | No |
| Plain loads and stores, checks, and `VarHandle` fences between them | Yes |
| A branch between them, also one that leaves the method or skips the second region | Yes. Each way out that does not reach the second region leaves the monitor. |
| A way to the second region that does not come through the first | Yes. That way enters the monitor earlier. |
| A call, a new object, a loop, another monitor, or an access that is not plain between them | No |
| The monitor of a constant object, with a branch between them | No |
| The monitor of a class, as with `static synchronized` methods | No |

A region inside another of the same monitor goes only if a method that was taken in has a monitor, and not if it is the monitor of a class. OpenJ9 does all this from its hot level on. The compiler here has no levels, so each join is a choice of the script.

The table was read in OpenJ9 0.63.1's sources and seen on Semeru 21.0.13, most of it on 25.0.5 too. Simpler than the real JVM: a call always keeps two regions apart, while OpenJ9 can look into a small one.

## Its intrinsics

OpenJ9 has code of its own for fewer of the JDK's methods than [HotSpot](compiler.md#hotspots-intrinsics), and only its compiler uses it. The interpreter runs the JDK's Java code. Which method runs in a machine on OpenJ9 therefore depends on the caller and on the processor:

| Method | Called from compiled code | Called from the interpreter |
|---|---|---|
| `ArraysSupport.vectorizedMismatch` (`Arrays.equals`, `mismatch`, `compare`) | OpenJ9's code | Java |
| `ArraysSupport.vectorizedHashCode` | OpenJ9's code on x86, POWER and s390x, Java on ARM | Java |
| `StringCoding.countPositives` | OpenJ9's code. On x86, a compile can inline the Java code instead. | Java |
| `StringLatin1.indexOf`, `indexOfChar`, `compareTo` with lengths, `inflate` to a `char[]`; `StringUTF16.indexOfCharUnsafe`, `toBytes` from a `char[]` | OpenJ9's code | Java |
| `StringUTF16.indexOf` with lengths, `indexOfUnsafe`; `StringLatin1.inflate` to a `byte[]` | OpenJ9's code on x86, ARM and s390x, Java on POWER | Java |
| `CRC32C` | OpenJ9's code on ARM, POWER and s390x, Java on x86 | Java |
| `Arrays.equals`, SHA-3, Base64, and the other string methods of HotSpot's list | Java | Java |
| MD5, SHA-1, SHA-2, AES, GHASH, ChaCha20, Poly1305 | One step for each load and store, as for HotSpot. IBM Semeru calls OpenSSL for these. | Same. |
| `CRC32`, `Adler32`, `System.arraycopy`, zlib | As for HotSpot: a C library or the JVM does them. | Same. |
| Methods that only calculate, and `BigInteger` arithmetic | As for HotSpot. No other thread can observe a difference. | Same. |

The model gives OpenJ9's code the same loads and stores as HotSpot's, one step for each. The Java code of a method that OpenJ9 has no code for can be inlined by its compiler.

`machine.intrinsics` reports `"compiled"` for a method that only compiled code has its own code for, and `"off"` where Java runs. `machine.intrinsic(name)` turns HotSpot's code on for every caller, which saves steps in parts of a run not under test. `machine.intrinsic("all", steps="compiled")` restores OpenJ9's behavior.

The list was read in OpenJ9 0.63.1's sources. Which algorithms OpenSSL runs was seen on Semeru 21.0.13 and 25.0.5.

## Native methods

OpenJ9 calls a native method with no barrier of its own on Linux, from the interpreter and from compiled code. HotSpot has a [full barrier](memory.md) there. Many of the JDK's native methods call back into the JVM, and that is a full barrier in OpenJ9. A machine on OpenJ9 therefore has:

- No barrier at a native method that HotSpot's compilers replace by their own code, such as `Object.getClass`, `System.nanoTime` and `Thread.currentThread`, whether the caller is interpreted or compiled.
- A full barrier at the JDK's other native methods, such as `Thread.yield`, `Thread.holdsLock` and `LockSupport.park`.

A store followed by `Object.getClass`, `System.nanoTime` or `System.arraycopy` and then by a load was seen to be overtaken by the load on Semeru 21.0.13, interpreted and compiled. Simpler than the real JVM: all native methods of the second kind have the barrier, including those that do not call back.

## Monitors reserved for one thread

OpenJ9 can reserve a monitor for one thread. That thread then enters and leaves it with plain loads and stores, without a barrier or a locked instruction. When another thread wants the monitor, OpenJ9 stops the first thread at a safepoint, and the monitor is an ordinary one from then on. The other thread therefore sees everything that the first one did.

| Memory | Which monitors are reserved |
|---|---|
| `x86`, `s390x` | Those of `java.lang.StringBuffer` and `java.util.Random` objects, but not of subclasses. The first thread that enters gets the reservation, with a locked instruction. |
| `power` | Those of any object except an array, once the same thread has entered three times and no other thread has in between. |

On `power`, two counters for each class decide how its new objects start:

- After ten reservations and no cancellation, new objects are reserved from the first enter.
- After ten cancellations, new objects have ordinary monitors.
- Otherwise a new object starts as in the table. Large counts are compared by their ratio, as in OpenJ9.

What a program can observe:

- A store before or inside a reserved monitor can still be waiting when the thread loads after it. With an ordinary monitor on `x86`, the enter waits for the thread's stores.
- On `power`, a racy reader can see a store made after leaving a reserved monitor before one made inside it.
- This holds in compiled code. The interpreter has a full barrier when it enters, whether the monitor is reserved or not, and from JDK 24 on also when it leaves.

Compiled code on `x86` enters any monitor that the thread already holds in the same way, without a locked instruction.

`machine.look("locks")` lists the reserved monitors and the thread that each is reserved for.

The behavior on `x86` was seen on Semeru 21.0.13 and 25.0.5. The rest was read in OpenJ9 0.63.1's sources. Simpler than the real JVM: compiled code decides how a new object starts when the object is made; OpenJ9 decides when it compiles the method. The options that change reservation, such as `-XlockReservation` and `-XX:-GlobalLockReservation`, are refused.

## On `arm` and `power` memory

On these memories the code for a volatile access, a fence, a compare-and-swap or a monitor differs from JVM to JVM. A machine on OpenJ9 gets OpenJ9's instructions, never HotSpot's. `arm` and `power` have what OpenJ9's compiler emits. `arm-interpreted` and `power-interpreted` have what its interpreter does. A method runs with the interpreter's instructions until it is compiled, on the `-mixed` memories (`arm-mixed`, `power-mixed`), where each thread has the instructions of what runs its method. The JDK version makes no difference, except on `power` where the interpreter leaves a monitor that stays the thread's own.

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
| End of a constructor with a final field | `dmb ishst` | Same, also without a final field. |
| After `new` | Not modelled. | `dmb ishst` |
| Opaque access | Plain. | As a volatile one, on `arm-interpreted` only. |
| Compare-and-swap, every mode | `casal` | `dmb ishst`, `casal`, `dmb ish` |
| Compare-and-swap on `arm-8.0` | `ldxr`, `stlxr` in a loop, then `dmb ish`. A mismatch leaves the loop before the store and the barrier. | `dmb ishst`, the loop, `dmb ish`, always. |
| Monitor enter | A full barrier. | Same. |
| Monitor exit | `stlr` | `dmb ishst`, `str` |
| Exit of a monitor that a thread waits on | A full barrier. | Same. |

On `power` (POWER8 and later):

| Access | Compiled code | Interpreter |
|---|---|---|
| Volatile or acquire load | Load, `isync`. No branch stands between them, so the `isync` orders nothing in the processor's model. | Same. |
| Volatile store | `lwsync`, store, `sync` | Same. |
| Release store, `lazySet` | `lwsync`, store | As a volatile store. |
| `fullFence` | `sync` | Same. |
| `acquireFence`, `loadLoadFence` | `isync`, which orders nothing. | Same. |
| `releaseFence`, `storeStoreFence` | `lwsync` | Same. |
| End of a constructor with a final field | `lwsync` | Same, also without a final field. |
| After `new` | Not modelled. | `lwsync` |
| Opaque access | Plain. | As a volatile one, on `power-interpreted` only. |
| Compare-and-swap, every mode | `lwsync`, `lwarx`, `stwcx.` in a loop, then `sync`. A mismatch leaves the loop before the store and the `sync`. | `lwsync`, the loop, `sync`, always. |
| Monitor enter | `lwarx`, `stwcx.`, a branch, `isync` | `sync` before it and `isync` after it. |
| The first three enters of an object's monitor, which can lead to a [reservation](#monitors-reserved-for-one-thread) | `sync` before it and `isync` after it. | Same. |
| Enter of a monitor that is reserved for the thread, or that it already holds | Plain loads and stores. | `sync` |
| Exit of a monitor that is reserved for the thread, or that it still holds afterwards | A plain store. | The same up to JDK 23; `sync` from JDK 24 on. |
| Monitor exit | `lwsync`, store | Same. |
| Exit of a monitor that a thread waits on | A full barrier, then the store. | Same. |

Some of these rows are weaker than HotSpot's, and the model then has results that it does not have with HotSpot. They follow from the rows and from the processors' published models; no real processor was run for them.

- On `arm`, a volatile store can be seen before an earlier plain load in its thread is done: `dmb ishst` orders stores only.
- On `arm-8.0`, a compare-and-swap that fails in compiled code orders nothing.
- On `power`, a volatile load does not keep later loads behind it, nor does a compare-and-swap that fails in compiled code.

The JDK's Java code for an opaque access calls the method for a volatile one. The `-mixed` memories treat an opaque access as a plain one, because the JDK's code can already be compiled while the program's is interpreted.

## Not built

- The barrier that compiled code has after `new`.
- The 4 bytes by which an object grows for its hash code when a collection moves it. `Unsafe`'s offsets of static fields are not OpenJ9's.
- The options of a Semeru's `options.default` in `RuntimeMXBean.getInputArguments()`.
- Attaching an agent in native code. [Java agents](jvm.md#java-agents) can be attached.
- The levels of OpenJ9's compiler. There is one compile, and each rule [above](#its-compiler) is a choice in it, whatever the level.
- One turn of a loop made ahead of the loop.
- Plain accesses by `Unsafe` of 1 or 2 bytes to a field. They count as an access to any place.
- Stores by `Unsafe` that a loop gathers. Each turn makes its own.
- Inlining of the JDK's Java loops for the smaller types and the bitwise access modes of a `VarHandle`. They stay calls, which gives nothing new to observe.
- [Vector loops](#vector-loops) over arrays in fields that are loaded once ahead of the loop, over `byte` arrays, with an inlined call or a shift in the loop, or that only add up.
- `armv7` memory: choosing OpenJ9 there is refused. Its instructions for a 32-bit processor were not read.
- macOS, Windows, and 32-bit platforms.
- With a JDK that is not a Semeru: OpenJ9's own Java classes. Line numbers in stack traces and messages when a library is not found can differ.
- Lines after the first in a `VerifyError` message.
- OpenJ9's own threads other than the Finalizer thread, such as those of its compiler and collector. `JvmCpuMonitorMXBean` therefore reports no time for them.
- The maximum heap size cannot be changed during a run: `isSetMaxHeapSizeSupported()` returns false.
- The machine reports no hypervisor, so there is no `HypervisorMXBean`, and `GuestOSMXBean` throws a `GuestOSInfoRetrievalException`.
- Native thread IDs are the process ID plus the order of the threads, not the kernel's numbers.
- The build date in `java.vm.info` and `java.fullversion`.
- The order in which the verifier loads classes, and constraints between class loaders after one of them was collected.
- IBM Semeru calls OpenSSL for digests, ciphers, RSA, and elliptic curves. Here, the JDK's Java classes do that work [block by block](#its-intrinsics), with the same results. A garbage collection can occur between two blocks. AES in ECB and CTR mode runs in Java on Semeru; here it takes the same steps as the other modes.
- The vector instructions of OpenJ9's intrinsics. Each load is one array element, or up to 8 bytes where two arrays are compared. The order in which its code loads was not compared with a real OpenJ9.
- OpenJ9's code for encoding text to ISO 8859-1 or ASCII. The Java code runs, as a call that is never inlined.
- The age at which it releases a soft reference, and the files it writes on an `OutOfMemoryError`.
