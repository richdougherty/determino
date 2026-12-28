# The JVM

The machine interprets real class files, the program's and the JDK's own, unmodified, and does beneath them what
HotSpot does.

## JDK versions

- HotSpot behaviour is modelled for JDK 21 and 25, tried with 21.0.13 and 25.0.5.
- The JDK is `jdk="DIRECTORY"` in `world.java(...)`, or else `JAVA_HOME`'s. One world can hold both versions.
- 21 is the oldest that runs. 22 to 24 count as 25 and have not been tried.
- Of the JDK, `lib/modules`, `lib/tzdb.dat` and the files under `conf` are read. None of its classes are replaced.
- The system of the JDK decides the system of the machine: see [macos.md](macos.md) and [windows.md](windows.md).
- The machine was written for JDK 21 and runs much of 25. The 40 test programs tried on both print what a real JDK 25
  does.

## 32 bits

A machine of 32 bits is got with `bits=32` in `world.java(...)` (Java `.bits(32)`, the debugger `--bits 32`, the Rust
program `bits:32`). This tells the 64-bit JDK that is there that its processor has 32 bits. A JDK for 32-bit x86 Linux,
given with `jdk=`, is a 32-bit machine without being told. A 32-bit JDK for Windows or macOS is refused. The
processor and its barriers go by the memory: see [memory, 32 bits](memory.md#32-bits).

- A plain `long` or `double` (field, static, array element, plain `VarHandle` or `Unsafe` access) is loaded and stored
  in two halves of 4 bytes. Another thread can come between them and see half of a new value (JLS 17.7 allows it).
  Volatile, opaque and acquire/release accesses are one piece.
- HotSpot does it in one instruction in some places; the model always takes two halves. That they come right after one
  another is one of the ways it can go.
- The low half goes first. The step [`high`](../points-and-steps.md#steps) (Python `thread.high_first()`, Java
  `highFirst()`) does the high one first; it can only be chosen before the first half. Where
  the access can be put off, as on `arm` and `armv7`, `high` isn't offered: putting the low half off (`later`) does it.
- References and compressed class pointers have 4 bytes. An object's header has 8 bytes instead of 12, an array's 12
  (16 before elements of 8 bytes).
- Identity hashes have 25 bits instead of 31. `Unsafe.addressSize()` is 4, `sun.arch.data.model` 32.
- Each virtual thread has a platform thread of its own, as HotSpot has no continuations on these ports. Their stack
  traces show `ThreadBuilders$BoundVirtualThread`.
- On 32-bit ARM strings always have two bytes per character: HotSpot has compact strings off there.

Field layouts, hashes, addresses and the traces of virtual threads gave the same output as a real HotSpot 21 for 32-bit
x86 (Debian's openjdk-21 21.0.13, i386). JDK 25 has a port for 32-bit ARM
but none for x86 any more; two test programs were run with it, on `armv7`.

## Start and end of a program

- The first thread does what HotSpot does before `main`: thread groups, its `Thread` object, `System.initPhase1`,
  `initPhase2` (the modules) and `initPhase3` (the application's class loader).
- `world.java(...)` gives a machine whose JVM has started and stands before the main class. With `start=False` it has
  not begun. The seed, limits, collector and options are set before the start.
- When `main` returns, its thread waits until the other non-daemon threads are gone. It then runs the shutdown hooks
  under a new `Thread` object named `DestroyJavaVM` and ends the process with status 0, or 1 if `main` threw.
- A process also ends by `System.exit`. `machine.status` gives the exit status.

## Class path, jars and the launcher

| What to run | In Python |
|---|---|
| A class in a directory of class files | `world.java("classes", "Main")` |
| A jar's main class | `world.java("main.jar")` |
| A jar with others beside it in a directory | `world.java("dir", "main.jar")` |
| A class with a class path | `world.java("dir", "Main", class_path="a.jar,lib/b.jar,.")` |

- The files are put under `/app`.
- `lib/*` in a class path stands for the jars of a directory, in the order of their names. A real JVM takes them in
  the order in which the file system gives them.
- With a jar or a class path of more than one directory, the JDK's own launcher and class loader (`LauncherHelper`,
  `BuiltinClassLoader`, `URLClassPath`) find the program's classes. So `Class-Path`, `Multi-Release`, sealed packages
  and services are as the JDK has them. If the path is one directory, the JVM reads the class files itself.
- `arguments=[...]` is what `main` is given. `processors=N` is how many processors a program is told of (default 4);
  it does not change how many threads go on.

## Class loading and initialization

- A thread loads a class when it first needs it, with `open`, `read` and `close` on the machine's disk
  (`/jdk/NAME.class`, `/app/NAME.class`).
- What an instruction names is looked up when a thread first comes to it.
- Classes are initialized as HotSpot 21 does it. The class's lock is held only to look at how far the class is and to
  say so, not while the initializer runs. A thread that finds another at it waits, reports `RUNNABLE`, and is not
  woken by an interrupt. Two threads whose classes need each other wait for ever.
- Interfaces above a class are initialized with it if they declare a method with a body.
- After a failed initialization, later uses throw `NoClassDefFoundError` with the first failure as its cause.
- A package-private method is overridden only within its package (JVMS 5.4.5).

## Class loaders

Class loaders of the program's own work, including `URLClassLoader` over a directory or jars. A class is known by its
name and its loader. The names in its class file are looked for by a call of its loader's `loadClass`, once each, in
the order seen on a real JVM. As there:

- Whoever asks a loader that is not parallel capable, or defines a class in it, holds the loader's monitor.
- Of two threads that define one class at once, the later gets a `LinkageError`.
- A class that was not found stays not found for the class that named it, and the error has the loader's as its cause.
- Package-private and private members of another loader's class cannot be reached; the errors have HotSpot's words.
- A nest holds only if its host, as the class's loader finds it, is of the same loader and lists the class.

## Java agents

`-javaagent:JAR=OPTIONS`, as an option of the machine's JVM, names a jar on the machine's disk; a path without `/` at its beginning is one of the program's directory. Several run in the order given.

- The first thread calls `premain` when the JVM is up, before it loads the main class. If `premain` throws, the JVM ends with status 134, and without the jar or its manifest's `Premain-Class` with status 1.
- Transformers are called by the thread that defines a class, before its bytes are read: first those that can't be asked again, then those that can. What one throws is seen by nobody.
- `redefineClasses` and `retransformClasses` change all classes of a call in one step, for which all threads stand still. A call that is under way goes on in the old version; every later one, also from there, goes to the new. What HotSpot refuses is refused with its message.
- `getAllLoadedClasses`, `getObjectSize`, and jars for the boot loader and the class path work.

Simpler than on a real JVM: transformers aren't told of the JDK's own classes as they load, new versions aren't verified, and a jar for the boot loader is read whole when it is given. `Boot-Class-Path` in a manifest and prefixes of native methods stop the run.

A JVM **attaches** an agent to another one on its machine, or with `-Djdk.attach.allowAttachSelf=true` to itself, by `com.sun.tools.attach.VirtualMachine`. A thread named "Attach Listener" calls `agentmain`, beside whatever the program's threads do. It says HotSpot's warning first, unless the JVM has `-XX:+EnableDynamicAgentLoading`. Simpler: there is a thread for each agent and no files, signal or socket, and `load` is the only word that a JVM knows. The JVM that gets the agent needs a class path of a jar, or of more than one place.

## Verification

A program's class is verified (JVMS 4.10.1) before it is initialized or its members are listed by reflection, with the
classes above it first and its own lock held. To see that one class is a subclass of another, both have to be loaded.
So, as in HotSpot:

- A loader is asked for these classes then, not at the instruction that needs them.
- If one is missing, `NoClassDefFoundError` comes from the first use of the class that names it. Some libraries catch it
  there to learn whether another library is present.
- A wrong class file throws `VerifyError`.

The JDK's own classes are taken to be right. `-XX:-BytecodeVerificationRemote` switches this off (a
real JDK 21 wants `-XX:+UnlockDiagnosticVMOptions` before it, which is understood here, too).
It takes some of the start: a program with Spring runs a tenth longer with it.

Held against HotSpot 21 and 25: the guest `Verifies`, which prints which classes a loader is asked for, what a missing one
leads to and what wrong ones are refused for, gives the same output. To see that nothing right is refused, every class of
JDK 21 and 25 went through, and 99,268 classes from 220 published jars, of the compilers for Java, Kotlin, Scala, Groovy
and Clojure: none was refused.

## Modules

- The modules are the JDK's own: its code resolves them at the start and makes the `Module` objects, which reflection
  and method handles ask.
- The JVM keeps the packages, what each module reads and exports, and the check when an instruction names a class. So
  `setAccessible` on the inside of `java.base` throws `InaccessibleObjectException`, and code that names a class which
  is not exported gets an `IllegalAccessError`, in a real JVM's words.
- `options=["--add-opens=java.base/java.lang=ALL-UNNAMED"]` opens a package as for the `java` command. So do
  `--add-exports=`, `--add-reads=`, `--add-modules=` (all written with `=`) and `Add-Opens` in a jar's manifest.
  `-Dname=value` goes in `options` too.
- A program can define module layers of its own.

## Services and resources

- `ServiceLoader` finds the providers named in `META-INF/services` on the class path and those that the JDK's modules
  provide.
- The program's class loader answers `loadClass`, `getResource` and `getResourceAsStream`.
- A `jrt:` URL opens a file of the JDK's.

## Linking errors

A program compiled against other versions of some classes than it finds gets what a real JVM gives: the type thrown,
where from and in which words, with 21 and with 25. This holds also through method references, method handles and
reflection.

| What changed | Thrown |
|---|---|
| A field or method is gone, has another type, or changed between static and not | `NoSuchFieldError`, `NoSuchMethodError`, `IncompatibleClassChangeError` |
| A final field is written by another class | `IllegalAccessError` |
| A class became an interface, the reverse, or abstract | these, and `InstantiationError` |
| An object's class lacks the method, hides it, or has two defaults for it | `AbstractMethodError` and others |
| A class above is now final, sealed or an interface, or a final method is overridden | a linking error, as on a real JVM |

For the fourth row, the words depend on whether the instruction has worked before,
and on whether an interface has any default method.

## Processes and signals

A program can start others, by `ProcessBuilder` or `Runtime.exec`:

- `/jdk/bin/java`, on Windows `C:\jdk\bin\java.exe`, which is what `java.home` and `ProcessHandle.current().info().command()` lead to: another JVM of the
  same JDK. It takes `-cp`, `-jar`, `-D`, `-ea`, `-Xmx`, the options for modules, and those that only say how fast or with
  which collector it works. Another option stops the run by name, and so do `JAVA_TOOL_OPTIONS` and its like.
- A program that the script plays: see `Machine.program` and [the guide](../../guides/started-programs.md).
- Any other program that is on the disk stops the run by name. For one that isn't there, or may not be run, Java's
  `IOException` comes, as it should.

A child has the environment, the directory and the three streams that it was given. Its start is one step, in which its
program is there or isn't; a real one is there for a moment before that shows. Children live on when the one that started
them ends. Held against HotSpot 21 and 25: the program `Spawns` gives the same output.

Signals: `Process.destroy`, or a script's `process.terminate()`, sends `SIGTERM`. A JVM starts the thread `SIGTERM handler`
then, which runs the shutdown hooks while all other threads go on, and ends with 143. One that hasn't come as far as to look
after signals just ends. `destroyForcibly` and `process.kill()` send `SIGKILL`. `sun.misc.Signal` works for a program's own
handlers. The step `signal m/p/n` sends any other.

On Windows:

- `destroy` is `destroyForcibly`: the process ends at once with status 1, and no hook runs. `process.terminate()` isn't there.
- A program gets one line instead of words. Java puts quotes around a word with a blank, but does nothing about quotes within
  it, so `a "b" c` arrives as `a b c`. `java.exe` puts the names that are there in place of a word such as `*.txt`.
- A program's name with a path is taken as it stands, and then with `.exe`. Without a path it is looked for in the JDK's `bin`,
  the parent's own directory, the system's and `PATH`: with `.exe` if it has no dot.
- Which program is found, which error comes if none is, what words arrive, and how waits end, was held against a real Windows
  Server 2025. There `children()` counted one more than here. A file that is no program is always error 193 here, where the real
  one says 216 for some.

`System.getenv` tells what the script gave as `environment`; nothing, if it gave none.

## Threads and monitors

- Entering a monitor is first a try (`try lock`), which is always possible. Only if another thread has the monitor does
  the thread report `BLOCKED` and wait (`lock`). On 25 it tries once more in between (`try again`), and if that fails it
  is in the monitor's queue.
- A wait is three steps: into the wait set; woken (notified, interrupted or time over); the monitor taken back.
  A notified thread takes the monitor back once it is free (`again`). One that left the wait by itself tries first
  (`try again`), and reports `BLOCKED` and waits if another has it. On 25 a notified thread is in the monitor's queue
  and takes the monitor back when its turn comes.
- The notify step answers which threads it woke.
- HotSpot 21 can lose a `notify`, against what Java promises: a thread that is interrupted at that moment can throw
  `InterruptedException` although it was the one notified, and nobody else is. A real one was seen to do so, twice in
  millions of rounds. The step `overlook` does it; `world.can()` doesn't list it, so a search never takes it.
- A thread can be woken with no notify: HotSpot chooses whom it wakes when a monitor is let go, lets it go, and then
  wakes that thread by the event that a wait uses too (`wake who waited`). If the thread has had the monitor by then
  and waits, it wakes from that wait.
- `Thread.getState()` answers as HotSpot does: a thread stores its own state before it waits, sleeps, parks or blocks
  on a monitor that another has, and again after. Whoever notifies a thread stores `BLOCKED` for it. These are plain
  stores like any other, so the [memory model](memory.md) applies.
- `java.util.concurrent`'s locks are the JDK's own code.
- `synchronized` methods, static ones too, `Thread.holdsLock` and interrupts work.
- `StackWalker`, stack traces of other threads and `Thread.getAllStackTraces` work. HotSpot stops all threads at once
  to get all traces; here they are asked one after the other.
- For an `Arena` that is closed while another thread reads its memory, the closing thread stops each other thread for
  a moment, as HotSpot's handshake does, and looks whether it is inside such an access. If so, 21 refuses to close and
  25 throws in the thread that is inside. After that moment each of the two has seen what the other stored.

## Virtual threads

Virtual threads work as in OpenJDK 21 or 25, with scoped values and structured concurrency. Their states, pool and
timers are the JDK's own Java code. The JVM's part puts a continuation's frames away and brings them back, perhaps on
another thread. `machine.look("threads")` also shows the frames of those parked without a carrier.

| A virtual thread that | JDK 21 | JDK 25 |
|---|---|---|
| is under a class initializer or another native frame | keeps its carrier | keeps its carrier |
| parks while it has a monitor | keeps its carrier, so a program can hang | leaves its carrier |
| waits for a monitor | keeps its carrier, so a program can hang | leaves its carrier |
| is in `Object.wait` | keeps it; the pool starts another if it may | leaves its carrier |

On 25:

- A monitor belongs to the virtual thread. Whoever lets the monitor go tells the thread that has waited longest, and
  until that one has tried, nobody else is woken. The JDK's own thread then has it run again. It can find the monitor
  taken by a thread that came by, and leaves once more.
- So a platform thread can stay blocked at a free monitor: a virtual thread before it in the queue was told and gets
  no carrier. A real JDK 25 stood still in each of four runs of such a program (test program `Stranded`), and ended in
  each of four with the platform thread first in the queue. From 25.0.6 on such a thread looks from time to time by
  itself, as when the [quirk](quirks.md) `platform-thread-stranded` is off.
- A virtual thread that cannot leave its carrier looks for the monitor from time to time by itself. Simpler here: it
  may do so at any moment; HotSpot does after 1, 8, 64 and 512 ms and then each second.

## Method handles, lambdas and proxies

- The JDK's code of `java.lang.invoke` (method handles, `VarHandle`s, call sites) and `java.lang.reflect.Proxy` runs
  unmodified. The JVM does beneath it what HotSpot does: it asks the JDK once what a call stands for
  (`MethodHandleNatives.linkMethod`, `linkCallSite`, `linkDynamicConstant`), looks members up for a `MemberName`,
  jumps to the method a `MemberName` holds, and defines classes from bytes, hidden ones too.
- Plain lambdas, string concatenation, records' methods and pattern switches are built directly by this JVM, not by
  the JDK's code. What that does not cover (for example serializable lambdas) goes through the JDK's code.
- A lambda that captures nothing is one object for each place in the code.
- If two threads link one call site at once, both get the same object. A dynamic constant has one value for all places
  that load it.
- Method type, method handle and dynamic constants work.
- `VarHandle` views of byte arrays and of heap and direct `ByteBuffer`s, and `CRC32C`, work.

Test programs held against real JDK 21 output: `Handles`, `Proxies`, `Vars`, `Dyn` (lambdas, switches, hidden
classes), `Notes` (annotations) and `Kept` (object streams).

## Reflection, annotations and serialization

- Reflection works on methods, constructors, fields and arrays, with a real JVM's checks, widening and messages.
  Generic signatures, nesting, and questions about records and enclosing classes work.
- Annotations at run time work: defaults, repeated, inherited and on parameters.
- Object streams work, with records, enums, serializable lambdas and `writeObject`/`readObject`.
- The order of methods and constructors given by reflection is one of those [Java leaves open](#what-java-leaves-open).

## Null-pointer messages

A `NullPointerException` that the JVM itself throws says what HotSpot says, for example
`Cannot read field "next" because "a.next" is null`. It uses the names of locals if the class file has them, and
`<parameter1>` or `<local4>` if not; this is the same on 21 and 25. HotSpot's odd cases are kept: where an
`invokedynamic` gave the null, the message ends after `because "`.

## Native methods

- The JDK's native methods are provided by class, name and signature. One table serves all JDK versions. A few methods
  that do have a body are provided in the same way.
- A native method's return has a full fence, as HotSpot's wrapper for native calls has. Those that the JDK marks
  `@IntrinsicCandidate` have none, since HotSpot may compile them in place. `park` and `unpark` are marked too but do
  have the fence: HotSpot 21 was seen to call them.
- For some Java methods marked so, the machine has code of its own, as HotSpot has:
  [HotSpot's intrinsics](compiler.md#hotspots-intrinsics).
- The JDK's own native libraries count as linked into the JVM. A native method that is not provided stops the run with
  `NotModelled`.

## Object layout

Fields, array elements and hidden fields are where HotSpot 21 puts them with 4-byte references (for [32 bits](#32-bits)
see there):

- a 12-byte header;
- array elements from offset 16;
- `Unsafe` scales of 1, 2, 4 and 8, and 4 for references;
- `@Contended` padding, of the JDK's classes too.

Compared once with a real JDK 21: the offsets of all instance fields of 3,710 classes of `java.base`, and of 4 others,
showed no difference. 10 JFR event classes were left out, since JFR adds fields to them at run time.

Sizes of objects are HotSpot's, except that a lambda object counts 16 bytes whatever it captured. Everything that is
made counts, collected or not, although HotSpot's compiler might not have made some of it.

## Differences between JDK 21 and 25

Compared from 21.0.13 to 25.0.5. Each version has its own behaviour here, except where said.

| What | 21 | 25 |
|---|---|---|
| `SystemProps.Raw` | 39 properties | 40: `native.encoding`, `stdin.encoding` new; others moved |
| `java.vm.specification.version` | 21 | 25 |
| Thread id of `main` | 1 | 3 |
| `jdk.internal.vm.Continuation` | initialized when needed | initialized before `main` |
| Order of fields in an object | numbers, then references | references first if the class above ends with one |
| Times and modes of files | `utimes0` | `utimensat0`, `fchmodat0`; nanoseconds |
| `StackWalker`'s frames | classes, or `StackFrameInfo` with a `MemberName` | always objects; other flags, counts |
| Owner of a monitor | the thread that runs | the virtual thread, if there is one |
| A continuation that yields with a monitor held | is refused | yields |
| Who gets a monitor next, and whom `notifyAll` lets in first | newcomers first, mostly; here anyone may, in any order | the first that came is woken alone until it has tried; any that comes by may be quicker |
| Cause given when an initializer met the end of stack or heap | none, if there was no room to make it | the error itself, without a trace |
| Interface call, a method not abstract, class has no method or two defaults | `AbstractMethodError` from the call | from a method that HotSpot makes; two defaults give `IncompatibleClassChangeError` |
| Message for a class that a sealed one does not permit | `cannot inherit from sealed class` | says why |
| First line of the trace of `Object.wait(-1)` | `Object.wait0` | `Object.wait` |
| Closing an arena in use (`ScopedMemoryAccess.closeScope0`) | says whether no thread was inside | throws in the thread inside |

Also new in 25 and provided: `FileInputStream.isRegularFile0`, `UnixFileDispatcherImpl.available0` and `isOther0`,
and a `PhantomReference.clear0` of its own that does the same; `FileKey.init` writes an array rather than two fields.
`Class.isArray`, `isInterface`, `isPrimitive`, `getModifiers` and `getProtectionDomain` read fields in 25; here they
ask the JVM on both, and the fields stay empty, which `Unsafe` would show.

Not there for 25: `ThreadSnapshot.create` and `VectorSupport.getCPUFeatures`. See also [memory.md](memory.md) for
differences in barriers.

## References, finalizers and garbage collection

A collection is one step. It finds what can still be reached and clears the weak and phantom references to the rest.
What follows (reference queues, `Cleaner`, `WeakHashMap`, finalizers) is the JDK's own code on its own threads. A
collection happens only when it is asked for:

| `world.java(...)` | `System.gc()` | `machine.collect()` | The JDK's threads for it |
|---|---|---|---|
| `gc=False` | does nothing | no | never begin; no finalizer is written down |
| no `gc` argument | collects | no | begin with the first `System.gc()` |
| `gc=True` | collects | at any time | begin before `main`, as in a real JVM |

It also happens when the heap is full.

- It stops the program, as HotSpot's Serial collector does: the step is possible only when every thread's stores are in
  memory, and all threads have then seen what was stored before it.
- Soft references stay, unless `machine.collect(soft=True)`.
- A frame holds what is in its slots until the method ends or the slot is used again, as HotSpot's interpreter has it.
  Compiled code lets go after the last use. `thread.forget(...)` with one of `thread.idle` does that, whoever runs the
  method: only for a local that nothing reads any more.
- A collection takes all that nobody can reach. `machine.collect(keep=[...])`, with entries of `machine.would_clear()`,
  leaves those objects and all that they lead to, as a collection of a part of the heap would.
- The order in which cleared references are handed over is not fixed by Java. It is the order in which they were made,
  or another by `seed=N`. `machine.collect(first=[...])` puts some ahead.
- `machine.look("gone")` shows what the next collection would take and what each thread can forget.
- An open file that is let go of is closed only with `gc=True`.

## Running out of stack and memory

- A thread's stack ends by itself, where that of a real JVM's interpreter (`-Xint`) does: a call takes a fixed number of bytes, one
  word for each local and for each operand that its caller has left on its stack, and room for a monitor. So the depth depends
  on the JVM, the system, the processor and the methods. For example, on Linux `void f() { f(); }` goes 10,728
  calls deep on x86-64 and 20,654 on 64-bit ARM; with ten `int` locals it is 5,619 and 11,266.
- `-Xss` and `-XX:ThreadStackSize`, in `options=`, change the size for all threads, and `new Thread(group, task, name, size)` for one, as
  on HotSpot: not below a least size, and rounded up to a page. OpenJ9 takes no notice of the second.
- With its compilers a real JVM usually gets deeper, and to another depth in each run: we saw 10,727 to 59,010 for the same method. A
  program that needs a depth between the two can fail here and run there.
- Measured on real JVMs: HotSpot on Linux (x86-64, ARM of 64 and 32 bits) and OpenJ9 on x86-64. Read, not measured: Windows and
  macOS. Other processors have ARM's numbers. Not counted: the native frames of a call that the JVM makes into Java.
- `stack=N` sets another limit: N calls of Java methods, whatever they take. The JDK's start needs some 25.
- The heap has the limit that a real JVM takes: a quarter of the machine's 8 GB, and 1 GB with 32 bits. `-Xmx64m` or `-XX:MaxHeapSize=N`, in
  `options=`, or `heap=N` in bytes set another. The JDK's start needs less than 400 KB. With a limit of your own the JDK's threads for cleared
  references begin before `main`, as with `gc=True`; with `gc=False` nothing is cleared.
- Direct buffers have the heap's limit, or that of `-XX:MaxDirectMemorySize`. The JDK's own code counts them.
- `thread.until_it_can_fail("stack" | "heap" | "start")`, then `thread.fail()`, lets one thing fail that the thread
  stands before: a call, as if the stack ended there; a new object, as if the heap were full; the start of a thread, as
  if the system had no more.
- As in HotSpot: a `StackOverflowError` comes on entry to a method; the methods of the JDK's locks finish first
  (`@ReservedStackAccess`) and then throw. Before an `OutOfMemoryError` there is a collection, and one that clears soft
  references. Four of these errors have a trace; after them all threads get the same one.
- With `fail`, a call can fail although a deeper one before it had room. In a real JVM that needs a larger frame or
  compiled code.
- Two states seen also on real JDKs 21 and 25: when an `ArrayDeque` cannot grow for want of memory, all its elements
  are gone; a `HashMap.put` can throw although the entry is in.

## What Java leaves open

A real JVM may answer these differently in each run or on each machine: hashes of objects with no `hashCode` of their
own, the order of `Set.of` and `Map.of`, the order of methods and constructors by reflection, the kernel's random
bytes, and the order of cleared references.

- Here they are the same in every run. By default hashes count up as objects are made, and methods come in the class
  file's order. So a real JVM's order can differ, for example in the text of an annotation.
- `seed=N` gives another choice of all of them; the same N gives the same choice. The seed picks among answers; it does
  not list them all. Without `seed`, the second machine of a world has seed 1, the third 2, and so on.
- The bits of a floating result that isn't a number, such as `0.0 / 0.0`, are those that HotSpot's interpreter gives on
  x86-64, on every emulated processor and whatever computer determino runs on. A real ARM machine gives others.
  `Math.fma` gives the plain `NaN`. `floatToRawIntBits` and `doubleToRawLongBits` show them.
- The order in which threads print follows from the steps, which whoever drives the world picks.

## Zip and jar files

`java.util.zip`, `java.util.jar`, the zip file system, `jar:` URLs, `URLClassLoader` over jars and signed jars work.

- Compression is determino's own code, and its state is part of the world. It makes the choices of zlib 1.3, so that
  sizes and bytes are those of the JVM it was compared with. It was held against that JVM on some 45,000 random inputs
  (all levels, three strategies, flushes, dictionaries, small buffers, changes of level, damaged data); no difference
  was found, which does not show that there is none. A JDK with another zlib may give other bytes.
- Some 130 class paths and 1,576 lines of `Deflater` and `Inflater` answers were compared too; the differences that
  remain are on this page.

## What works

With output equal to OpenJDK 21's, among others: all number types, exceptions and printed stack traces, static
initialization, interfaces with default methods, enums, records, pattern switches, arrays of arrays, `HashMap`,
`TreeMap`, `ConcurrentHashMap`, sorting, streams and parallel streams, `toUpperCase`, `ReentrantLock`, `Condition`,
read-write locks, `Semaphore`, `CyclicBarrier`, `CountDownLatch`, blocking queues, `ConcurrentLinkedQueue`, atomics,
thread pools, `CompletableFuture`, `FutureTask`, clocks, `sleep`, timed waits, scheduled pools, `printf` and
`String.format` of numbers, `DecimalFormat`, `NumberFormat`, `MessageFormat`, `Scanner`, `DateTimeFormatter`
patterns, time zones, locales other than English, `MessageDigest` (MD5, SHA-1, SHA-2, SHA-3), `UUID` and `Base64`.

Some of these were run in only 3 mixed orders on each of 3 memory models: a sample of orders, not a search.

All bytecodes are there, `jsr` and `ret` too: 283 small programs that between them use every JVM instruction give a
real JVM's answer, except for an identity hash that two of them print.

With `setThreadContentionMonitoringEnabled(true)`, `ThreadInfo` tells how long a thread was blocked and waited, by the
machine's monotonic clock. As in HotSpot, times from before are forgotten, a wait that has begun already isn't measured, and
a notified thread counts as both waiting and blocked until it has the monitor again.

`ProcessHandle` tells of the machine's processes: number, program, arguments, user, when each began and how long it ran.
The program is `/jdk/bin/java`, and on Linux its arguments are told as far as the first empty one, as a real JDK does.
`System.console()` is null. `System.loadLibrary`, `ModuleFinder.ofSystem` and unaligned `Unsafe` accesses work to the
extent that real servers (Kafka 4.1.0, ZooKeeper 3.9.7) asked for them. `InetAddress` finds a kernel without IPv6, unless [the machine has it](network.md#ipv6).
The memory beans tell how much of the heap is used. They have a pool for the heap and one for classes, which is always
0, and no collectors. They tell the highest use, too. Six VM options can be asked for: see [limits.md](../limits.md).

## Servers that have run

- A Kafka 4.1.0 broker that is its own controller, with a client that makes a topic, sends three records and reads them
  back: on 21 and 25 it prints what it does on a real JVM.
- Three ZooKeeper 3.9.7 servers, each a machine with an ext4 disk, and a client on a fourth. With the leader's machine
  losing power, cut off for a while, or all three losing power at once, the servers chose a leader again, the client
  went on and what had been confirmed was there. That is one run of each, straight ahead, which says nothing of other
  orders. The disk wrote as soon as a machine's threads all waited, so little was on its way when the power failed.

## Not modelled, or simpler

**Verification and linking**

- Class files before version 50 are not verified, and one of version 50 that is found wrong is let through: HotSpot has
  an older verifier for these.
- A class's methods are verified in the class file's order. HotSpot goes by where in memory their names are, so which of
  two classes a loader is asked for first can differ.
- Loader constraints (JVMS 5.3.4) are not checked.
- For a class that a sealed one does not permit, the words for one of another package or module are not there.
- Where the JDK's own loaders do not find a class, the `ClassNotFoundException` that causes the `NoClassDefFoundError` shows none
  of their frames in its trace.
- A call site whose linking failed is linked again at the next call; a real JVM throws the same error without trying.

**Modules, reflection and messages**

- A program that is a module is started with `options=["--module=app/app.Main"]`, and the files are then its module path: a directory of
  modules, or of jars. A class path beside a module path can only be had by a JVM that the program starts.
- `ModuleReader.list` of a JDK module stops by name.
- Defining a module over a package that the loader already has unnamed-module classes of is not refused.
- `StackWalker.getCallerClass` does not refuse a caller that is itself `@CallerSensitive`.
- The option that turns off helpful null-pointer messages is not there.

**Execution**

- No method is compiled unless the script says so: see [compiler.md](compiler.md).
- No address is used again, so a run can make 4 GB of objects in all; more stops by name.
- Native code by JNI cannot be loaded (`UnsatisfiedLinkError`). Of `java.awt` images work that nothing is drawn on.
- Native calls through `java.lang.foreign` can't be made: `Linker.nativeLinker()` throws
  `UnsupportedOperationException`.
- `ProcessBuilder` and `Runtime.exec` start only [`java` and what the script plays](#processes-and-signals).
- The management beans tell a JVM's uptime, its threads and classes, the machine's free memory and how many files are
  open. How busy the processors or the process are isn't measured: the beans say -1, as they may.
- There is [no flight recorder](../limits.md#it-ends-otherwise-than-on-a-real-jvm), as on a JVM built without it.
- A thread's processor time (`getThreadCpuTime`) is the time that went by in its own steps, so it grows only with a
  [pace](time.md#layers); a tick is nobody's. All of it counts as user time. What a thread allocated is counted to the
  byte, with no buffers of its own as in HotSpot, and only what is in the heap.
- `ThreadMXBean` tells what each thread waits for, who has it, and what it holds itself, all at one moment;
  `findDeadlockedThreads` finds a circle. As in HotSpot, a thread that only waits for one of the circle can be told with
  them, and one that was notified and wants its monitor back is not. The program `Dumps` was held against real JDKs 21
  and 25. A lambda has no frame of its own in a trace, where HotSpot shows its hidden class.

**Collection**

- Collectors that work beside the program are not modelled.
- A slot does not say whether it holds a number or a reference, so a number that equals an object's address keeps that
  object. Java allows any object to stay, so this only leaves out outcomes.
- Classes, their loaders and interned strings always stay. Room is not used again, so a collection saves no memory.
- `getGarbageCollectorMXBeans` is empty.

**Limits**

- Every frame counts as one, whatever its size.
- Some things that the JVM itself makes (`Class` objects, arrays of what was read) count but never fail.
- Metaspace has no end, nor has memory outside the heap, but for the JDK's own count of direct buffers.
- A continuation that comes back does not look for room on the stack.

**Jar and zip**

- Each call of zlib to compress or expand is one step that reads all its input; the output is stored byte by byte.
- The `java` command's own look at a jar before the JVM starts is not there, so a file that is no jar gives another
  message.

In the code: `src/jvm/mod.rs`, `src/jvm/thread.rs`, `src/jvm/heap.rs`, `src/os/monitors.rs`, `src/os/jvms.rs`, `src/jvm/native/mod.rs`, `src/jvm/native/invoke.rs`, `src/jvm/resolve.rs`, `src/jvm/loaders.rs`,
`src/jvm/modules.rs`, `src/jvm/collect.rs`, `src/jvm/continuations.rs`, `src/jvm/limits.rs`, `src/jvm/layout.rs`, `src/jvm/nulls.rs`,
`src/jvm/version.rs`, `src/zip/deflate.rs`, `src/zip/inflate.rs`.
