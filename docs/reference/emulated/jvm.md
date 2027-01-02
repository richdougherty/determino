# The JVM

The machine interprets real, unmodified class files from both the program and the JDK, and performs HotSpot's underlying operations beneath them.

## JDK versions

- The machine models HotSpot behaviour for JDK 21 and 25, tested with 21.0.13 and 25.0.5.
- Set the JDK with `jdk="DIRECTORY"` in `world.java(...)`, or use `JAVA_HOME` by default. One world can hold both versions.
- A runtime made with `jlink` works too, also with `--compress=zip-N` or `--compress=2`. One made with `--compress=1` is rejected with an error.
- JDK 17 for Linux runs too, tested with 17.0.9 and 17.0.21: see [JDK 17](#jdk-17). It is the oldest version that runs, and versions 18 to 20 do not run. Versions 22 to 24 count as 25 and have not been tested.
- One early-access build of the next JDK runs on Linux, 28-ea+29: see [JDK 28](#jdk-28-early-access). Versions 26 and 27 count as 28 and have not been tested.
- From the JDK, the machine reads `lib/modules`, `lib/tzdb.dat`, and the files under `conf`. It replaces none of the JDK's classes.
- The JDK's operating system determines the machine's operating system: see [macos.md](macos.md) and [windows.md](windows.md).
- The machine targets JDK 21 and runs much of JDK 25. The 40 test programs tried on both print what a real JDK 25 does.

## 32 bits

Create a 32-bit machine with `bits=32` in `world.java(...)` (Java `.bits(32)`, the debugger `--bits 32`, the Rust program `bits:32`). This tells a 64-bit JDK that its processor has 32 bits. A 32-bit x86 Linux JDK given with `jdk=` creates a 32-bit machine automatically. A 32-bit JDK for Windows or macOS is rejected. The processor and its barriers follow the memory configuration: see [memory, 32 bits](memory.md#32-bits).

- A plain `long` or `double` access (field, static field, array element, plain `VarHandle`, or `Unsafe` access) is loaded and stored in two 4-byte halves. Another thread can run between them and see half of a new value (JLS 17.7 allows this). Volatile, opaque, and acquire/release accesses occur in one piece.
- HotSpot performs these accesses in one instruction in some places; the model always uses two halves. Performing the two halves consecutively is one possible schedule.
- The low half goes first. The step [`high`](../points-and-steps.md#steps) (Python `thread.access_high_first()`, Java `accessHighFirst()`) runs the high half first; you can choose it only before the first half. Where the access can be deferred, as on `arm` and `armv7`, `high` is not offered: deferring the low half (`later`) achieves this.
- References and compressed class pointers are 4 bytes. An object header is 8 bytes instead of 12, and an array header is 12 bytes (16 before 8-byte elements).
- Identity hashes have 25 bits instead of 31. `Unsafe.addressSize()` returns 4, and `sun.arch.data.model` is 32.
- Each virtual thread has its own platform thread, because HotSpot has no continuations on these ports. Their stack traces show `ThreadBuilders$BoundVirtualThread`.
- On 32-bit ARM, strings always have two bytes per character because HotSpot turns compact strings off there.

Field layouts, identity hashes, addresses, and virtual thread stack traces gave the same output as a real HotSpot 21 for 32-bit x86 (Debian's openjdk-21 21.0.13, i386). JDK 25 has a port for 32-bit ARM but none for x86; two test programs were run with it on `armv7`.

## Start and end of a program

- The first thread performs HotSpot's startup steps before `main`: thread groups, its `Thread` object, `System.initPhase1`, `initPhase2` (the modules), and `initPhase3` (the application class loader).
- `world.java(...)` returns a machine whose JVM has started and stands before the main class. With `start=False`, it has not started. Set the seed, limits, collector, and options before starting.
- When `main` returns, its thread waits until all other non-daemon threads finish. It then runs the shutdown hooks under a new `Thread` object named `DestroyJavaVM` and exits with status 0, or 1 if `main` threw an exception.
- A process also exits via `System.exit`. `machine.status` returns the exit status.

## Class path, jars and the launcher

| What to run | In Python |
|---|---|
| A class in a directory of class files | `world.java("classes", "Main")` |
| A jar's main class | `world.java("main.jar")` |
| A jar with others beside it in a directory | `world.java("dir", "main.jar")` |
| A class with a class path | `world.java("dir", "Main", class_path="a.jar,lib/b.jar,.")` |

- The files are placed under `/app`.
- `lib/*` in a class path stands for the jars in that directory, sorted by name. A real JVM takes them in the order the file system returns them.
- With a jar or a class path of more than one directory, the JDK's own launcher and class loader (`LauncherHelper`, `BuiltinClassLoader`, `URLClassPath`) locate the program's classes. `Class-Path`, `Multi-Release`, sealed packages, and services work as in the JDK. If the class path is a single directory, the JVM reads the class files directly.
- `arguments=[...]` sets the arguments passed to `main`. `processors=N` sets how many processors are reported to the program (default 4); it does not change how many threads run. `machine.set_processors(n)` changes the reported number during a run, as a container's new CPU limit does.

## Class loading and initialization

- A thread loads a class when it first needs it, using `open`, `read`, and `close` on the machine's disk (`/jdk/NAME.class`, `/app/NAME.class`).
- What an instruction names is resolved when a thread first reaches that instruction.
- Classes are initialized as in HotSpot 21. The class's lock is held only to check and update the initialization state, not while the initializer runs. A thread that finds another thread initializing the class waits, reports `RUNNABLE`, and is not woken by an interrupt. Two threads whose classes need each other wait forever.
- Interfaces above a class are initialized with it if they declare a method with a body.
- After a failed initialization, later uses throw `NoClassDefFoundError` with the first failure as its cause.
- A package-private method is overridden only within its package (JVMS 5.4.5).

## Class loaders

Program-defined class loaders work, including `URLClassLoader` over a directory or jars. A class is identified by its name and its loader. Names in its class file are resolved by calling its loader's `loadClass`, once each, in the order seen on a real JVM. As on a real JVM:

- A thread calling a loader that is not parallel capable, or defining a class in it, holds the loader's monitor.
- If two threads define the same class at the same time, the second gets a `LinkageError`.
- A class that was not found stays not found for the class that named it, and the error has the loader's error as its cause.
- If linking a lambda or another `invokedynamic` call fails with a `LinkageError` (including `BootstrapMethodError`), every later execution of that call throws the same error without calling the bootstrap method again. As in HotSpot, only the first error has a cause.
- Package-private and private members of another loader's class cannot be accessed; the errors use HotSpot's wording.
- Loader constraints (JVMS 5.3.4): if a method or field is used across loaders, or overridden in another loader, both loaders must have the same class for each name in its type. Otherwise a `LinkageError` with HotSpot's message is thrown. A constraint ends when one of its loaders is collected.
- A nest holds only if its host, as resolved by the class's loader, belongs to the same loader and lists the class.

## Java agents

`-javaagent:JAR=OPTIONS`, passed as a JVM option, names a jar on the machine's disk; a path without a leading `/` is resolved relative to the program's directory. Multiple agents run in the order given.

- The first thread calls `premain` after the JVM starts and before it loads the main class. If `premain` throws, the JVM exits with status 134; if the jar or its manifest's `Premain-Class` is missing, it exits with status 1.
- Transformers are called by the thread defining a class, before its bytes are read: first non-retransformable transformers, then retransformable ones. Exceptions thrown by a transformer are discarded.
- `redefineClasses` and `retransformClasses` update all classes in a call in one step, during which all threads stand still. A call already under way continues in the old version; every later call, including calls made from an old version, goes to the new version. Requests that HotSpot rejects are rejected with its message.
- `getAllLoadedClasses`, `getInitiatedClasses`, `getObjectSize`, and adding jars to the boot loader and the class path work, as does `Boot-Class-Path` in the manifest.
- An agent can wrap a native method: it gives the method another name with a prefix (`setNativeMethodPrefix`) and adds a Java method of the old name. The JVM then finds the native code by the name without the prefix. In a [library that the script supplies](../../guides/native-libraries.md), the function keeps its old name too.
- With `Launcher-Agent-Class` in the manifest of the program's own jar, the launcher calls that class's `agentmain` before `main`.

Transformers are told of the JDK's own classes too: of those that load after the agent has started, by the thread that loads them, except while that thread is in a transformer of the same agent.

Compared against HotSpot 21 and 25: a program whose agents change its own classes and the JDK's gives the same output.

Simpler than on a real JVM: a transformer gets no `ProtectionDomain` for a class of the JDK, two threads that load the same one at once may both call the transformers, new versions are not verified, and a jar for the boot loader is read whole when added. `getInitiatedClasses` of the boot or the platform loader lists the classes that this loader defines.

A JVM **attaches** an agent to another JVM on its machine, or with `-Djdk.attach.allowAttachSelf=true` to itself, via `com.sun.tools.attach.VirtualMachine`. A thread named "Attach Listener" calls `agentmain` alongside the program's threads. It prints HotSpot's warning first unless the JVM has `-XX:+EnableDynamicAgentLoading`. Simpler: there is a separate thread for each agent without files, signals, or sockets, and `load` is the only command a JVM supports. The target JVM needs a class path of a jar or multiple entries. `VirtualMachine.list()` lists the JVMs of the machine.

On a Semeru JDK, attaching uses OpenJ9's own Java code: the two JVMs talk over a socket, and the agent runs on the target's thread "Attachment portNumber: N". Compared with Semeru 17, 21 and 25. Simpler: the JVMs find each other without files or a semaphore, so the target's thread "Attach API wait loop" exists only briefly. An agent in native code stops the run. Byte Buddy 1.17.5 and Mockito 5.18.0 attach themselves there.

## Verification

A program's class is verified (JVMS 4.10.1) before it is initialized or its members are listed by reflection, with its superclasses verified first and its own lock held. Checking whether one class is a subclass of another requires loading both. Thus, as in HotSpot:

- A loader is asked for these classes during verification, not at the instruction that uses them.
- If one is missing, `NoClassDefFoundError` is thrown on the first use of the class that names it. Some libraries catch it there to check whether another library is present.
- An invalid class file throws `VerifyError`.
- Flags that contradict each other, such as an abstract final class, throw `ClassFormatError` when the class is defined. 288 combinations for class files of Java 1.4 to 17 were compared with real JDKs 21, 25, and 28 and with Semeru 21 and 25.
- Names of classes, fields and methods, descriptors, and the kinds of constants in a class file are checked by the rules of its version, as are fields, methods and interfaces that appear twice. 966 class files were compared with real JDKs 17, 21, 25, and 28 and with Semeru 17, 21 and 25.

The JDK's own classes are assumed valid. `-XX:-BytecodeVerificationRemote` disables verification on HotSpot and has no effect on OpenJ9 (on a real HotSpot it must be preceded by `-XX:+UnlockDiagnosticVMOptions`, which is also accepted here). Verification increases startup time: a program using Spring takes 10% longer to start with it enabled.

Compared against HotSpot 21 and 25: the test `Verifies`, which prints which classes a loader is asked for, what a missing class causes, and why invalid classes are rejected, gives the same output. Every class of JDK 21 and 25, plus 99,268 classes from 220 published jars (from the Java, Kotlin, Scala, Groovy, and Clojure compilers), ran through verification and none was rejected.

## Modules

- The modules are the JDK's own: JDK code resolves them at startup and creates the `Module` objects queried by reflection and method handles.
- The JVM tracks packages, what each module reads and exports, and the access check when an instruction names a class. Calling `setAccessible` on internals of `java.base` throws `InaccessibleObjectException`, and code naming a class that is not exported gets an `IllegalAccessError` with a real JVM's error message.
- `options=["--enable-preview"]` enables preview features. Without it, a class compiled with them throws `UnsupportedClassVersionError`, as on a real JVM.
- `main` can be any method that the JDK's version of `java` accepts. On JDK 25, that includes an instance method and one without parameters. On JDK 21, those need `--enable-preview`. If the main class cannot be loaded or has no such method, the console shows the launcher's error message, and the program exits with status 1.
- `options=["--add-opens=java.base/java.lang=ALL-UNNAMED"]` opens a package as for the `java` command. `--add-exports=`, `--add-reads=`, `--add-modules=`, `--enable-native-access=`, and from JDK 24 on `--illegal-native-access=` (all written with `=`), and `Add-Opens` in a jar's manifest work the same way. `-Dname=value` also goes in `options`.
- A program can define its own module layers.

## Services and resources

- `ServiceLoader` finds the providers listed in `META-INF/services` on the class path and those that the JDK's modules provide.
- The program's class loader implements `loadClass`, `getResource`, and `getResourceAsStream`.
- A `jrt:` URL opens a file from the JDK.

## Linking errors

A program compiled against different versions of classes than it finds gets what a real JVM gives: the same exception type, throw site, and wording, on both JDK 21 and 25. This holds for method references, method handles, and reflection as well.

| What changed | Thrown |
|---|---|
| A field or method is gone, has another type, or changed between static and not | `NoSuchFieldError`, `NoSuchMethodError`, `IncompatibleClassChangeError` |
| A final field is written by another class | `IllegalAccessError` |
| A class became an interface, the reverse, or abstract | these, and `InstantiationError` |
| An object's class lacks the method, hides it, or has two defaults for it | `AbstractMethodError` and others |
| A class above is now final, sealed or an interface, or a final method is overridden | a linking error, as on a real JVM |

For the fourth row, the error message depends on whether the instruction has worked before and on whether an interface has any default method.

## Processes and signals

A program can start other processes using `ProcessBuilder` or `Runtime.exec`:

- `/jdk/bin/java` (on Windows, `C:\jdk\bin\java.exe`), which `java.home` and `ProcessHandle.current().info().command()` point to: this starts another JVM of the same JDK. It accepts `-cp`, `-jar`, `-D`, `-ea`, `-Xmx`, module options, `-version`, `--version`, `-showversion`, `--show-version`, and options that only state how fast or with which collector it runs. Any other option stops the run by name, as do `JAVA_TOOL_OPTIONS` and similar variables.
- The JDK's command-line tools beside it: `jar`, `jarsigner`, `javac`, `javadoc`, `javap`, `jdeprscan`, `jdeps`, `jimage`, `jlink`, `jmod`, `keytool` and `serialver`. Each is a JVM that runs the tool's main class. `-J` passes an option to that JVM.
- A scripted program: see `Machine.register_program` and [the guide](../../guides/started-programs.md).
- Any other program on disk stops the run by name. For a file that does not exist or may not be run, Java throws `IOException` as expected.

A child inherits the environment, working directory, and three standard streams given to it. Starting it is one step, in which its executable either exists or does not; on a real machine, a child exists briefly before that failure appears. Children live on after the process that started them exits. Compared against HotSpot 21 and 25: the program `Spawns` gives the same output.

Signals: `Process.destroy` or a script's `process.terminate()` sends `SIGTERM`. A JVM starts the thread `SIGTERM handler`, which runs shutdown hooks while all other threads continue, and exits with status 143. A JVM that has not yet initialized signal handling exits immediately. `destroyForcibly` and `process.kill()` send `SIGKILL`. `sun.misc.Signal` supports a program's own handlers. The step `signal m/p/n` sends any other signal.

On Windows:

- `destroy` is `destroyForcibly`: the process exits immediately with status 1, and no hook runs. `process.terminate()` is not available.
- A program receives one command line string instead of separate words. Java quotes a word containing a blank, but does nothing about quotes inside it, so `a "b" c` arrives as `a b c`. `java.exe` expands wildcards such as `*.txt` to matching file names.
- A program name with a path is tried as given, and then with `.exe`. Without a path, it is searched in the JDK's `bin`, the parent's directory, the system directory, and `PATH`, trying `.exe` if it has no dot.
- Which program is found, which error comes if none is found, what words arrive, and how waits end were compared against a real Windows Server 2025. There `children()` counted one more than here. A non-executable file always gives error 193 here, where Windows returns 216 for some files.

`System.getenv` returns what the script passed in `environment`, or nothing if none was given.

## Threads and monitors

- Entering a monitor starts with a try (`try lock`), which is always available. Only if another thread holds the monitor does the thread report `BLOCKED` and wait (`lock`). On JDK 25 it tries once more in between (`try again`), and if that fails it joins the monitor's queue.
- A wait has three steps: entering the wait set; waking (notified, interrupted, or timed out); and reacquiring the monitor. A notified thread reacquires the monitor once it is free (`again`). A thread that left the wait on its own tries first (`try again`), and reports `BLOCKED` and waits if another thread holds it. On JDK 25, a notified thread joins the monitor's queue and reacquires the monitor when its turn comes.
- The notify step returns which threads it woke.
- HotSpot 21 can lose a `notify`, against what Java promises: a thread interrupted at that moment can throw `InterruptedException` even though it was the one notified and no other waiter exists. A real HotSpot 21 was observed to do so twice in millions of runs. The step `overlook` models this; `world.possible_steps()` omits it, so a search never takes it.
- HotSpot checks that a method has left every monitor that its blocks entered. If a method returns with one, it throws `IllegalMonitorStateException`, and releases the monitor when that exception leaves the method. An exception that leaves such a method is replaced by it. OpenJ9 does not check, and the thread keeps the monitor. Code from `javac` always leaves its monitors; other compilers and generated bytecode may not. The model of C2 does not compile such a method, and nor does the real one.
- A thread can be woken without a notify: HotSpot selects a thread to wake when releasing a monitor, releases the monitor, and then wakes that thread using the event a wait uses (`wake who waited`). If that thread has acquired the monitor by then and is waiting, it wakes from that wait.
- `Thread.getState()` matches HotSpot: a thread stores its own state before waiting, sleeping, parking, or blocking on a monitor held by another thread, and again afterward. Whoever notifies a thread stores `BLOCKED` for it. These are plain stores like any other, so the [memory model](memory.md) applies.
- `java.util.concurrent` locks run the JDK's own code.
- `synchronized` methods, including static ones, `Thread.holdsLock`, and interrupts work.
- `StackWalker`, `SecurityManager.getClassContext`, stack traces of other threads, and `Thread.getAllStackTraces` work. HotSpot stops all threads at once to collect all traces; here they are queried sequentially.
- When an `Arena` is closed while another thread reads its memory, the closing thread stops each other thread briefly, as HotSpot's handshake does, and checks whether it is inside such an access. If so, JDK 21 refuses to close and JDK 25 throws in the reading thread. After that handshake, each of the two sees what the other stored.

## Permissions, assertions and options

- `AccessController` checks the protection domains of the methods on the stack, as the chosen JVM collects them: with `doPrivileged`, limited permissions, a `DomainCombiner`, and the context that a new thread inherits. JDK 25 does not have permissions.
- Assertions follow `-ea` and `-da` with classes and packages (`-ea:com.example...`), `-esa` and `-dsa`, and the methods of `ClassLoader` that switch them.
- `--finalization=disabled` (from JDK 18 on) and `-XX:-CompactStrings` work.
- `-D` does not change the properties that the JVM sets itself, such as `java.vm.name` and `java.vm.info`.
- On OpenJ9, `System.gc()` returns after its finalizer thread has handled what the collection found, or after one second.

## Virtual threads

Virtual threads work as in OpenJDK 21 or 25, including scoped values and structured concurrency. Their states, pool, and timers use the JDK's own Java code. The JVM saves a continuation's frames when it yields and restores them when it resumes, possibly on another thread. `machine.virtual_threads` lists the virtual threads with their state, what they wait for, their carrier, and their calls.

| A virtual thread that | JDK 21 | JDK 25 |
|---|---|---|
| is under a class initializer or another native frame | keeps its carrier | keeps its carrier |
| parks while it has a monitor | keeps its carrier, so a program can hang | leaves its carrier |
| waits for a monitor | keeps its carrier, so a program can hang | leaves its carrier |
| is in `Object.wait` | keeps it; the pool starts another if it may | leaves its carrier |

On JDK 25:

- A monitor belongs to the virtual thread. Whoever releases the monitor notifies the thread that has waited longest, and until that thread has tried, no other waiter is woken. A thread of the JDK's own then makes that virtual thread runnable. It may find the monitor taken by an arriving thread and yield again.
- As a result, a platform thread can stay blocked on a free monitor if a virtual thread ahead of it in the queue was notified and gets no carrier. A real JDK 25 hung in all four runs of the test program `Stranded`, and finished in all four runs when the platform thread was first in the queue. From 25.0.6 on, a stranded platform thread polls periodically on its own, matching the behaviour when the [quirk](quirks.md) `platform-thread-stranded` is off.
- A virtual thread that cannot leave its carrier polls for the monitor periodically. Simpler here: it may poll at any time; HotSpot polls after 1, 8, 64, and 512 ms and then every second.

## Method handles, lambdas and proxies

- The JDK's `java.lang.invoke` code (method handles, `VarHandle`s, call sites) and `java.lang.reflect.Proxy` run unmodified. Beneath them, the JVM performs HotSpot's operations: it asks the JDK once what a call stands for (`MethodHandleNatives.linkMethod`, `linkCallSite`, `linkDynamicConstant`), looks up members for a `MemberName`, invokes the method a `MemberName` holds, and defines classes from bytes, including hidden classes.
- Plain lambdas, string concatenation, record methods, and pattern switches are built directly by this JVM rather than by JDK code. Cases not covered (such as serializable lambdas) go through the JDK's code.
- A non-capturing lambda creates one object for each place in the code.
- If two threads link one call site at once, both get the same object. A dynamic constant evaluates to one value shared across all places that load it.
- Method type, method handle, and dynamic constants work.
- `VarHandle` views of byte arrays, heap `ByteBuffer`s, and direct `ByteBuffer`s, as well as `CRC32C`, work.

Test programs compared against real JDK 21 output: `Handles`, `Proxies`, `Vars`, `Dyn` (lambdas, switches, hidden classes), `Notes` (annotations), and `Kept` (object streams).

## Reflection, annotations and serialization

- Reflection works on methods, constructors, fields, and arrays, with a real JVM's checks, widening, and messages. Generic signatures, nesting, records, and enclosing classes work.
- Runtime annotations work, including defaults, repeated annotations, inherited annotations, and parameter annotations.
- Object streams work with records, enums, serializable lambdas, and `writeObject`/`readObject`.
- The order of methods and constructors returned by reflection is one of the behaviours [Java leaves open](#behaviour-that-java-does-not-specify).

## Null-pointer messages

A `NullPointerException` thrown by the JVM prints what HotSpot prints, for example `Cannot read field "next" because "a.next" is null`. It uses local variable names if the class file contains them, and `<parameter1>` or `<local4>` if not; this is the same on JDK 21 and 25. HotSpot's edge cases are preserved: when an `invokedynamic` produced the null, the message ends after `because "`.

## Native methods

- The JDK's native methods are implemented by class, name, and signature in a single table shared across all JDK versions. A few methods with Java bodies are implemented the same way.
- Returning from a native method executes a full fence, matching HotSpot's native call wrapper. Methods marked `@IntrinsicCandidate` have no fence, since HotSpot may compile them in place. `park` and `unpark` carry that annotation too, but keep the fence: HotSpot 21 was seen to call them.
- For some Java methods marked `@IntrinsicCandidate`, the machine uses its own code, matching HotSpot: see [HotSpot's intrinsics](compiler.md#hotspots-intrinsics). OpenJ9 has [fewer](openj9.md#its-intrinsics).
- The JDK's native libraries count as linked into the JVM. A native method that is not implemented stops the run with `NotModelled`.
- The native methods of other libraries are [supplied by a script](../../guides/native-libraries.md). `System.loadLibrary` and `System.load` find a library whose name the script gave, and its thread stays in the call until the script returns a value or throws. A garbage collection can run meanwhile, as on a real JVM.
- `sun.java.command` and `sun.java.launcher` are set as the `java` command sets them. `java.library.path` has the folders that OpenJDK's own builds use on each system, after those of `LD_LIBRARY_PATH` (`DYLD_LIBRARY_PATH` on macOS, `PATH` on Windows). The OpenJDK packages of a Linux distribution can have other folders there.

## The Vector API

Programs that use `jdk.incubator.vector` run with `options=["--add-modules=jdk.incubator.vector"]`. Each vector operation runs the JDK's Java code for it, which works lane by lane, as in HotSpot's interpreter. A program's results are the same as on a real JVM.

- `SPECIES_PREFERRED` is 256 bits on x86 (AVX2), and 128 bits on 64-bit ARM (NEON) and POWER (VSX). HotSpot for 32-bit ARM, s390x and RISC-V has 64 bits. `-XX:MaxVectorSize=N` in `options=` sets another width in bytes for HotSpot, such as 64 for AVX-512.
- Loading or storing a vector takes a separate memory access for each lane, lowest first, and other threads can run in between. A JIT compiler's code uses vector instructions, which are not modelled here: they may access the lanes in another order. For loops that C2 vectorizes by itself, see [vector instructions](compiler.md#vector-instructions).
- Vector code is slow here: each operation runs a few hundred bytecodes.

## Memory outside the heap

`Unsafe.allocateMemory`, `reallocateMemory`, and `freeMemory`, direct buffers, arenas, and mapped files work. [Wrong uses stop the run](../../guides/native-memory.md) with `NativeMemoryError`, unless `machine.check_native_memory` says otherwise.

- An allocation succeeds until the address space is used up. The JDK's own limit for direct buffers (`-XX:MaxDirectMemorySize`) applies as usual.
- By default, no address is assigned twice, and new memory is all zeros. With `reuse_addresses=True`, an allocation gets the block that was freed last among those of the same size, rounded up to 16 bytes. Allocating and freeing then act as full fences, as the lock of a real allocator orders them. The old contents stay, whereas a real allocator overwrites the first bytes of a freed block with its own data.
- `Unsafe` rounds sizes up to a multiple of 8 before it allocates, so an access up to 7 bytes past the requested size is not found. The same access is harmless on a real JVM.
- Two mappings of the same part of a file by one process have one address. An access through one of them after it was unmapped is found only when the other is gone as well.
- A read is uninitialized if no store to those bytes was executed before it. If another thread's store was executed but is not visible to the reading thread yet, the read returns zeros and is not reported.

## Object layout

Fields, array elements, and hidden fields are placed where HotSpot puts them with 4-byte references (for 32-bit layouts, see [32 bits](#32-bits)):

- a 12-byte header, or 8 bytes with compact object headers (`-XX:+UseCompactObjectHeaders`, from JDK 24 on; the default in JDK 28);
- array elements starting at offset 16;
- `Unsafe` scales of 1, 2, 4, and 8, and 4 for references;
- `@Contended` padding, including on JDK classes, and on a program's classes with `-XX:-RestrictContended`.

Checked once against a real JDK 21: the instance field offsets of 3,710 classes of `java.base` and 4 other classes showed no difference. Ten JFR event classes were excluded because JFR adds fields to them at runtime.

Object sizes match HotSpot, except that a lambda object counts as 16 bytes regardless of what it captures. Every allocated object counts toward memory usage, whether collected or not, even though HotSpot's compiler might not have allocated some of them.

## Differences between JDK 21 and 25

Compared from 21.0.13 to 25.0.5. Each version keeps its own behaviour here, except where noted.

| What | 21 | 25 |
|---|---|---|
| `SystemProps.Raw` | 39 properties | 40: `native.encoding`, `stdin.encoding` new; others moved |
| `java.vm.specification.version` | 21 | 25 |
| Thread id of `main` | 1 | 3 |
| `jdk.internal.vm.Continuation` | initialized when needed | initialized before `main` |
| Order of fields in an object | numbers, then references | references first if the superclass ends with one |
| Times and modes of files | `utimes0` | `utimensat0`, `fchmodat0`; nanoseconds |
| `StackWalker`'s frames | classes, or `StackFrameInfo` with a `MemberName` | always objects; other flags, counts |
| Owner of a monitor | the thread that runs | the virtual thread, if there is one |
| A continuation that yields with a monitor held | is refused | yields |
| Who gets a monitor next, and whom `notifyAll` lets in first | newcomers first, mostly; here anyone may, in any order | the first that came is woken alone until it has tried; any that comes by may be quicker |
| Cause given when an initializer met the end of stack or heap | none, if there was no room to make it | the error itself, without a trace |
| Interface call, a method not abstract, class has no method or two defaults | `AbstractMethodError` from the call | from a method that HotSpot makes; two defaults give `IncompatibleClassChangeError` |
| Message for a class that a sealed one does not permit | `cannot inherit from sealed class` | says why |
| First line of the trace of `Object.wait(-1)` | `Object.wait0` | `Object.wait` |
| Closing an arena in use (`ScopedMemoryAccess.closeScope0`) | reports whether no thread was inside | throws in the thread inside |

Also new in JDK 25 and implemented: `FileInputStream.isRegularFile0`, `UnixFileDispatcherImpl.available0` and `isOther0`, and a separate `PhantomReference.clear0` with the same behaviour; `FileKey.init` writes an array rather than two fields. `Class.isArray`, `isInterface`, `isPrimitive`, `getModifiers`, and `getProtectionDomain` read fields in JDK 25; here they query the JVM on both versions, and those fields stay empty, which `Unsafe` shows.

See also [memory.md](memory.md) for barrier differences.

## JDK 28 (early access)

Build 28-ea+29 of 17 December 2026 runs, so a program can be tried on what comes after JDK 25. It is one build, not a release: a later build can behave differently. Set `jdk=` to its directory.

| What | JDK 25 | JDK 28-ea+29 |
|---|---|---|
| Object headers | 12 bytes, or 8 with `-XX:+UseCompactObjectHeaders` | 8 bytes, or 12 with `-XX:-UseCompactObjectHeaders` |
| Gap before the first `@Contended` field | stays empty | takes a field that fits |
| `Unsafe.arrayBaseOffset` and `arrayIndexScale` of an array of arrays | 16 and 4 | `IllegalArgumentException` |
| Message for a store into an array of references that is `null` | `because "a" is null` | also mentions null-free arrays |
| `MinHeapFreeRatio` and `MaxHeapFreeRatio` with G1 | 40 and 70 | 0 and 100 |
| Options | `UseCompressedClassPointers` | `ZGCIntensity` |
| Value of `SoftMaxHeapSize` if none is given | maximum size of the heap | 0 |
| [Quirks](quirks.md) `c1-keeps-own-stores`, `c2-first-fence`, `platform-thread-stranded`, `riscv-full-fence` | present | absent |

HotSpot's instructions for memory accesses, fences, and monitors were compared in the source of 25 and this build, for the interpreter, C1, and C2; [memory.md](memory.md) names the two differences. Object layouts, options, and the output of 40 test programs were compared with the real build on x86-64.

Value classes (JEP 401) work with `--enable-preview`:

- `==`, `System.identityHashCode`, and `IdentityHashMap` compare what two objects hold. The JDK's own value classes, such as `Integer`, `Optional`, and `LocalDate`, behave the same way.
- `synchronized`, `wait`, `WeakReference`, and `Cleaner` throw for a value object, with HotSpot's messages.
- `compareAndSet` on a reference, in `VarHandle` and the `java.util.concurrent.atomic` classes, compares as `==` does.
- An invalid class file is rejected as by HotSpot, including one whose constructor does not set each strict field before `super()`.
- A field or an array element always holds a reference to a value, as HotSpot does with `-XX:-UseFieldFlattening -XX:-UseArrayFlattening`. By default, HotSpot on JDK 28 lays a value out inside its holder, and where the value's class is marked with the JDK's internal annotation `@LooselyConsistentValue`, a read that races with writes can see parts of two of them. That is not modelled: a read here always sees one whole value. The JDK's internal arrays that cannot hold `null` are not modelled, and neither are static fields marked strict: both stop the run with an error. `javac` generates neither.
- A field with the JDK's internal annotation `@NullRestricted` throws `NullPointerException` when `null` is stored in it, by `putfield`, reflection, a `VarHandle`, or a method handle, with HotSpot's messages. As in HotSpot, the annotation only counts if the field's class is a concrete value class that is loaded when the field's holder is defined; a class that the holder's class file lists in `LoadableDescriptors` is loaded first for this. HotSpot's log warning about an ignored annotation is not printed. If loading that class fails for another reason than a missing class file, the error is thrown, where HotSpot ignores it. A static field with the annotation is strict, and stops the run as above.
- C2 compares two references directly if one of them is known to have identity. Otherwise, it inlines the comparison, whose call of `ValueObjectMethods.isSubstitutable` it can also inline.
- In a class with strict fields, the store-store barrier for those fields precedes the call of the superclass's constructor. The barrier for other final fields stays at the end of the constructor.

Four programs that print about 150 results give the same output as the real build. One of them runs with each method compiled by C1 or C2.

Not modelled, or not compared:

- C2's profile of the classes that a comparison with `==` has met, and its comparison of small values without a call.
- What C2 does to loads, stores, and loops follows JDK 25. Only its rules for barriers were compared.
- New intrinsics that only save time run as Java code: `Int128Math`, and the arithmetic for SHA-3, Curve25519, and P-384.
- The build for macOS and Windows was not tried.

## JDK 17

A JDK 17 for Linux runs as JDK 21 does. 112 programs that use [libraries](../../software.md) such as Spring Boot, Netty, Hibernate, and Mockito print the same output as on a real JDK 17. The differences come from the JDK's own classes and the native methods beneath them:

- There are no virtual threads, and a `Thread` object holds its group, priority, and status itself.
- `StrictMath` is native code. The machine computes it with the same algorithms as the JDK (fdlibm 5.3): 16 methods gave the same bits as a real JDK 17 for thousands of numbers each.
- Reflection generates a class for a method that is called more than 15 times.
- Messages differ, for example `error=2, No such file or directory` for a program that cannot be started.
- Lambda classes have a number, as in `Till$$Lambda$1/0x...`.
- `Thread.stop`, `suspend`, and `resume` work. A thread in a wait, a sleep, or a park that is stopped throws the `ThreadDeath` where it would throw an `InterruptedException`. On HotSpot, a stopped thread is also interrupted, and a suspended thread finishes the native method that it is in. On OpenJ9, neither happens.
- With `-XX:+UseBiasedLocking` on x86, a monitor is kept for the first thread that enters it. Later entries by this thread have no barrier, so a load after the `synchronized` block can come before a store ahead of it. When another thread enters, the first one is stopped for a moment and the monitor becomes an ordinary one. After 20 such monitors of one class, the other monitors of the class are free again for the first thread that comes, and after 40 none is kept.
- Fewer methods are intrinsics. For example, `Integer.divideUnsigned` and `Double.isFinite` run as Java code, and `hasNegatives` stands in for `countPositives`.

The sources of HotSpot 17 and 21 were compared. The barriers of the interpreter, C1, and C2 are the same on x86-64, AArch64, 32-bit ARM, POWER, and s390x, and so are monitors, object headers, and the collectors' barriers. `determino versions` lists the known differences between 17 and 21, 21 and 25, and 25 and 28.

What is known to differ from a real JDK 17:

- C2's work on loops, inlining, and scheduling follows JDK 21. Only its barriers, locks, and loads were compared.
- The [quirks](quirks.md) that begin with JDK 21 are off.
- `-XX:+UseBiasedLocking` and `-XX:+UseHeavyMonitors` are modelled for x86 only. The number of monitors of a class that other threads took does not start again after 25 seconds.
- Compiled code receives the exception of `Thread.stop` at its next call. Real compiled code also receives it in a loop without calls.
- The old socket implementation (`jdk.net.usePlainSocketImpl`), and the incubating foreign-memory API stop the run with a message that names the missing method.
- JDK 17 for macOS and Windows was not tried.

## References, finalizers and garbage collection

A garbage collection is one step. It finds what is still reachable and clears weak and phantom references to everything else. Reference queues, `Cleaner`, `WeakHashMap`, and finalizers run as the JDK's own code on its own threads. A collection runs only when triggered:

| `world.java(...)` | `System.gc()` | `machine.collect()` | The JDK's threads for it |
|---|---|---|---|
| `gc=False` | does nothing | no | never begin; no finalizer is written down |
| no `gc` argument | collects | no | begin with the first `System.gc()` |
| `gc=True` | collects | at any time | begin before `main`, as in a real JVM |

It also runs when the heap is full. With `-Xmn4m` (or `-XX:NewSize=`, `-XX:MaxNewSize=`) in `options=`, it runs each time the program has allocated 4 MB since the last one, as a real JVM collects when its young generation is full. On OpenJ9, [half of that size](openj9.md#differences-from-hotspot) counts. This is still a collection of the whole heap.

- Collection stops the program, like HotSpot's Serial collector: the step is available only when every thread's stores are in memory, and afterward all threads have seen everything stored before it.
- Soft references remain unless `machine.collect(soft=True)` is used.
- A file that the program opened and can no longer reach is closed after a collection, by the JDK's `Cleaner`. Without `gc=True`, the files that are open are registered with it as `System.gc()` begins, not as they are opened.
- A program's class loader is collected with all its classes once no object, class, thread, or static field elsewhere leads to one of them. Hidden classes that are not strong are collected on their own. The test program `LoaderLeaks` tries 37 ways of holding a loader or letting it go, and prints what HotSpot 21 and 25 print; on OpenJ9, where an exception does not hold the classes in its stack trace, it prints what Semeru 21 prints.
- `machine.gc_root_path(object)` lists [what keeps an object](../../guides/failures.md#find-what-keeps-a-class-loader).
- A frame retains what is in its slots until the method ends or the slot is overwritten, matching HotSpot's interpreter. Compiled code drops references after their last use. `thread.clear_local(...)`, given one of `thread.dead_locals`, does that for a local that nothing reads anymore, regardless of how the method runs. `safepoint` of such a local says whether a real JVM could collect at this step: see [free memory while a method still uses it](../../guides/native-memory.md#free-memory-while-a-method-still-uses-it).
- OpenJ9's interpreter releases a local after its last use as well. With `jvm="openj9"`, a collection ignores the locals that nothing reads anymore, in every frame that is at a safepoint.
- A collection clears everything unreachable. `machine.collect(keep=[...])`, taking entries from `machine.clearable_references()`, keeps those objects and everything reachable from them, as a partial heap collection would.
- The order in which cleared references are handed over is not fixed by Java. By default it is the order in which they were created, or another order when `seed=N` is set. `machine.collect(first=[...])` puts selected references ahead.
- `machine.look("gone")` shows what the next collection would take and what each thread can forget.
- An unreferenced open file is closed on collection only when `gc=True`.

## Options

`options=` and [`determino-java`](../../guides/java-command.md) accept the options of the `java` command. These options have an effect:

| Option | Effect |
|---|---|
| `-Dname=value`, `--enable-preview`, `--add-modules`, `--add-exports`, `--add-opens`, `--add-reads`, `--enable-native-access`, `--illegal-native-access`, `-javaagent:`, and on JDK 28 `--illegal-final-field-mutation` and `--enable-final-field-mutation` | As in `java` |
| `-ea`, `-da`, `-ea:com.example...`, `-esa`, `-dsa` | Enables or disables assertions for all of the program's classes, a package, a class, or the JDK's classes |
| `-Xmx`, `-Xmn`, `-Xss` and their `-XX:` forms, `-XX:MaxDirectMemorySize` | [Limits of memory and stacks](#running-out-of-stack-and-memory) |
| `-XX:MaxRAMPercentage`, and `-XX:MaxRAM` on HotSpot | Sets the heap limit as a share of the machine's 8 GB, or of the memory given by `MaxRAM`. `-Xmx` takes precedence |
| `-XX:ActiveProcessorCount=N` | Sets the number of processors that the program sees. This determines the size of the common pool. With one processor, HotSpot chooses the serial collector |
| `-XX:+DisableExplicitGC`, and `-Xdisableexplicitgc` on OpenJ9 | `System.gc()` does nothing |
| `-XX:+ExitOnOutOfMemoryError` | When the heap is full, the process exits with status 3 without running shutdown hooks. HotSpot prints a line first |
| `-XX:+CrashOnOutOfMemoryError` | On HotSpot, the same with status 134. OpenJ9 ignores it |
| `--module-path`, `--limit-modules`, `--upgrade-module-path`, `--patch-module` | As in `java`. `--patch-module` works only for the program's own modules |
| `-XX:+UseSerialGC`, `-Xgcpolicy:`, and others that choose a collector | The names in the management beans |
| `--finalization`, `-XX:MaxVectorSize`, `-XX:+UseCompactObjectHeaders`, `-XX:-CompactStrings`, `-XX:-RestrictContended`, `-XX:-BytecodeVerificationRemote`, and [those for intrinsics](compiler.md) | As in `java` |
| `-XX:±UseFieldFlattening`, `-XX:±UseArrayFlattening`, and the four `-XX:±Use...ValueFlattening` options of JDK 28 | Accepted on JDK 28, after the unlock option that HotSpot requires for each. No value object is laid out inside its holder here. A program can only tell for values that are not atomic, so `-XX:+UseNullableNonAtomicValueFlattening` and `-XX:+UseNullFreeNonAtomicValueFlattening` are refused as not modelled |
| `-Xlog:disable`, `-Xlog:TAGS=off` | Accepted on HotSpot for one of the tags `all`, `aot` (from JDK 24 on), `cds`, `class`, `gc` and `safepoint` per selection, alone or with `*`. No JVM log is written in any case |
| `-version`, `-showversion`, `--list-modules`, `--describe-module=NAME`, `-help`, `-X`, `--dry-run` | As in `java`. All except `-showversion` run no program |

Options that only tune a JVM are accepted with no effect, such as `-Xms`, `-Xshare:`, `-XX:MaxGCPauseMillis`, `-XX:+HeapDumpOnOutOfMemoryError` and `-XX:TieredStopAtLevel`. `HotSpotDiagnosticMXBean` reports the values given. OpenJ9 also accepts its own options, such as `-Xshareclasses` and `-Xquickstart`.

Any other option, including logging that is switched on (`-Xlog`, `-verbose`), is refused before the program starts. A real OpenJ9 ignores unknown `-XX:` options instead.

## Running out of stack and memory

- A thread's stack overflows where a real JVM's interpreter (`-Xint`) does: each call takes a fixed number of bytes, one word per local and per operand left on the caller's stack, plus room for a monitor. Thus the depth depends on the JVM, operating system, processor, and methods. For example, on Linux, `void f() { f(); }` goes 10,728 calls deep on x86-64 and 20,654 on 64-bit ARM; with ten `int` locals it goes 5,619 and 11,266 calls deep.
- `-Xss` and `-XX:ThreadStackSize` in `options=` set the stack size for all threads, and `new Thread(group, task, name, size)` sets it for one thread, as in HotSpot: clamped to a minimum size and rounded up to a page. OpenJ9 ignores the constructor size parameter.
- With its compilers, a real JVM usually gets deeper, and to a different depth in each run: we observed 10,727 to 59,010 for the same method. A program needing a depth between the two can fail here and run there.
- Measured on real JVMs: HotSpot on Linux (x86-64, 64-bit ARM, and 32-bit ARM) and OpenJ9 on x86-64. Read from source, not measured: Windows and macOS. Other processors use ARM's numbers. Native frames of a call that the JVM makes into Java are not counted.
- `stack=N` sets another limit: N calls of Java methods, whatever they take. JDK startup uses around 25.
- The heap has the limit a real JVM chooses: a quarter of the machine's 8 GB, and 1 GB with 32 bits. `-Xmx64m` or `-XX:MaxHeapSize=N` in `options=`, or `heap=N` in bytes, sets another limit. JDK startup uses less than 400 KB. With a custom limit, the JDK's threads for cleared references start before `main`, as with `gc=True`; with `gc=False`, nothing is cleared.
- Direct buffers share the heap limit, or the limit from `-XX:MaxDirectMemorySize`. The JDK's own code counts them.
- `thread.until_it_can_fail("stack" | "heap" | "start")`, then `thread.fail()`, lets one operation that the thread stands before fail: a call, as if the stack ended there; an allocation, as if the heap were full; or starting a thread, as if the system had no more resources.
- As in HotSpot: a `StackOverflowError` is thrown on entry to a method; JDK lock methods (`@ReservedStackAccess`) finish first and then throw. Before an `OutOfMemoryError`, a collection runs, and then one that clears soft references. Four of these errors include a stack trace; subsequent ones share a single instance across all threads.
- With `fail`, a call can fail even though a deeper call before it had room. On a real JVM that requires a larger frame or compiled code.
- Two states also observed on real JDKs 21 and 25: when an `ArrayDeque` cannot grow due to lack of memory, all its elements are lost; `HashMap.put` can throw even though the entry is in the map.

## Behaviour that Java does not specify

A real JVM may answer these differently in each run or on each machine: identity hash codes of objects without their own `hashCode`, the order of `Set.of` and `Map.of`, the order of methods and constructors returned by reflection, the kernel's random bytes, and the order of cleared references.

- Here they are the same in every run. By default, hashes increment as objects are created, and reflection returns methods in class file order. A real JVM's order can differ, for example in the text of an annotation.
- `seed=N` selects another choice for all of them; the same `N` gives the same choice. The seed picks among possible answers; it does not enumerate them all. Without `seed`, the second machine in a world has seed 1, the third 2, and so on.
- The bit patterns of a floating-point `NaN` result such as `0.0 / 0.0` match what HotSpot's interpreter produces on x86-64, on every emulated processor and regardless of which computer determino runs on. A real ARM machine produces different bit patterns. `Math.fma` gives the canonical `NaN`. `floatToRawIntBits` and `doubleToRawLongBits` expose them.
- The order in which threads print output follows from the thread schedule chosen by whoever drives the world.

## Zip and jar files

`java.util.zip`, `java.util.jar`, the zip file system, `jar:` URLs, `URLClassLoader` over jars, and signed jars work.

- Compression is determino's own code, and its state is part of the world. It makes the same choices as zlib 1.3, so sizes and bytes match the JVM it was compared against. It was tested against that JVM on roughly 45,000 random inputs (all levels, three strategies, flushes, dictionaries, small buffers, level changes, and corrupted data); no difference was found, which does not show that there is none. A JDK built with another zlib may produce different bytes.
- Roughly 130 class paths and 1,576 lines of `Deflater` and `Inflater` output were also compared; the remaining differences are listed on this page.

## Features checked against OpenJDK 21

With output matching OpenJDK 21's, among others: all number types, exceptions and stack traces, static initialization, interfaces with default methods, enums, records, pattern switches, multidimensional arrays, `HashMap`, `TreeMap`, `ConcurrentHashMap`, sorting, streams and parallel streams, `toUpperCase`, `ReentrantLock`, `Condition`, read-write locks, `Semaphore`, `CyclicBarrier`, `CountDownLatch`, blocking queues, `ConcurrentLinkedQueue`, atomics, thread pools, `CompletableFuture`, `FutureTask`, clocks, `sleep`, timed waits, scheduled pools, `printf` and `String.format` of numbers, `DecimalFormat`, `NumberFormat`, `MessageFormat`, `Scanner`, `DateTimeFormatter` patterns, time zones, non-English locales, `MessageDigest` (MD5, SHA-1, SHA-2, SHA-3), `UUID`, and `Base64`.

Some of these were run in only 3 mixed schedules on each of 3 memory models: a sample of schedules, not a search.

All bytecodes work, including `jsr` and `ret`: 283 small programs that together use every JVM instruction produce a real JVM's output, except for an identity hash printed by two of them.

With `setThreadContentionMonitoringEnabled(true)`, `ThreadInfo` reports how long a thread was blocked and waited, using the machine's monotonic clock. As in HotSpot, prior times are discarded, a wait already under way is not measured, and a notified thread counts as both waiting and blocked until it reacquires the monitor.

`ProcessHandle` reports the machine's processes: number, executable, arguments, user, start time, and duration. The executable is `/jdk/bin/java`, and on Linux its arguments are reported up to the first empty argument, as a real JDK does. `System.console()` returns `null`. `System.loadLibrary`, `ModuleFinder.ofSystem`, and unaligned `Unsafe` accesses work to the extent required by Kafka 4.1.0 and ZooKeeper 3.9.7. `InetAddress` sees a kernel without IPv6 unless [the machine has it](network.md#ipv6). Memory beans report heap usage. They have one pool for the heap and one for classes (always 0), and no collectors. They also report peak usage. Six VM options can be queried: see [limits.md](../limits.md).

## Servers that have run

- A Kafka 4.1.0 broker acting as its own controller, with a client creating a topic, sending three records, and reading them back: on JDK 21 and 25 it prints what it prints on a real JVM.
- Three ZooKeeper 3.9.7 servers, each a machine with an ext4 disk, and a client on a fourth machine. When the leader machine lost power, was cut off temporarily, or when all three lost power at once, the servers elected a new leader, the client continued, and acknowledged data was preserved. Each case was one straight-ahead run, which tells nothing about other schedules. The disk wrote whenever all threads on a machine waited, so little data was in flight when power failed.

## Not modelled, or simpler

**Verification and linking**

- Class files older than version 50, and version 50 files that fail the initial check, do not state their types. They are verified by analysing the bytecode, as HotSpot's older verifier does, except that where two paths with different object classes merge, the result is treated as an object of any class. Such a file can be accepted where a real JVM rejects it, and error messages may differ.
- A class's methods are verified in class file order. HotSpot orders them by where their names sit in memory, so which of two classes a loader is asked for first can differ.
- When a class is not permitted by a sealed class, the error messages for another package or module are omitted.
- If a bootstrap method throws a `LinkageError` that is a class of the program's own, the call is linked again next time.

**Modules, reflection and messages**

- A modular program is started with `options=["--module=app/app.Main"]`, with the files forming its module path: a directory of modules or jars. A program on the class path can use modules too, with `--module-path` and `--add-modules`. `--patch-module` changes only the program's own modules.
- `StackWalker.getCallerClass` does not reject a caller that is itself `@CallerSensitive`.
- The option that disables helpful null-pointer messages is not supported.

**Execution**

- No method is compiled unless the script requests it: see [compiler.md](compiler.md).
- Objects and memory outside the heap have 32 GB of addresses together, as with HotSpot's compressed references; on 32 bits it is 2 GB. Each new object gets an address that no object had before, so an address identifies an object for the whole run. Only when no unused addresses are left are those of collected objects and freed blocks used again. If all addresses are still in use at that point, the run stops with a message that says so.
- References are always 4 bytes. A real JVM uses 8 bytes with a heap of 32 GB or more, and with `-XX:-UseCompressedOops`. In memory, a reference is the address divided by 8, as in HotSpot with a heap of 4 GB or more; with a smaller heap HotSpot stores the address itself. Only a program that reads a reference as an `int` through `Unsafe` sees the difference.
- Native code via JNI cannot be loaded (`UnsatisfiedLinkError`), but [a script can supply a library's methods](../../guides/native-libraries.md). `java.awt` images work as long as nothing is drawn on them.
- Programs can call C functions via `java.lang.foreign` if they are in the built-in part of the C library or [a script supplies them](../../guides/native-libraries.md#supply-c-functions-for-javalangforeign).
- `ProcessBuilder` and `Runtime.exec` start only [`java`, the JDK's tools, and scripted programs](#processes-and-signals).
- A program can read every attribute of the platform's management beans, and an unsupported attribute gives the error of a real JVM. The beans report the JVM's uptime, threads, classes, free machine memory, and open file count. Processor and process busyness are not measured: the beans return -1, as allowed. The compilation bean reports no time, and the committed virtual memory is the size of the heap limit.
- HotSpot's `DiagnosticCommand` bean has no operations, so `jcmd` commands cannot be called through it.
- The JVM's own threads, such as `Signal Dispatcher`, are not in thread dumps or thread counts.
- `HotSpotDiagnosticMXBean.dumpHeap` and a bean's `setVerbose(true)` stop by name. `dumpThreads` works; on Semeru 25 it writes only the threads' names, as a real one does.
- There is [no flight recorder](../limits.md#differences-from-a-real-jvm), matching a JVM built without it.
- A thread's CPU time (`getThreadCpuTime`) is the time elapsed in its own steps, so it increases only with a [pace](time.md#layers); timer ticks belong to no thread. All of it counts as user time. Thread allocation is counted to the byte, without HotSpot's per-thread buffers, and counts only heap allocations.
- `ThreadMXBean` reports what each thread waits for, who holds it, and what locks the thread holds itself, all at one instant; `findDeadlockedThreads` detects cycles. As in HotSpot, a thread merely waiting on a lock held by a deadlocked thread may be reported with them, while a thread that was notified and wants its monitor back is excluded. The program `Dumps` was compared against real JDKs 21 and 25. As in HotSpot, a dump includes the hidden frame of a lambda's class.

**Collection**

- Concurrent collectors are not modelled.
- Stack and local slots do not distinguish numbers from references, so a number equal to an object's address keeps that object alive. Java allows any object to stay alive, so this only omits outcomes.
- The JDK's own classes and interned strings are never collected.
- A collection releases the memory of the objects that no thread can reach, in pages of 4 KB. Before collecting, it flushes every thread's pending stores to memory so no thread can subsequently load a stale field value. On a real JVM, stopping all threads has the same effect. There is no separate young-generation (minor) collection, so without `-Xmn`, a run that never fills its heap and never calls `System.gc()` frees no memory.
- Memory that was never written consumes no memory of your computer. `new long[Integer.MAX_VALUE - 2]` (16 GB) works with `-Xmx31g`, so you can test code that calculates offsets into very large arrays.
- The management beans report the memory pools and garbage collectors for the chosen GC, using HotSpot's names. Choose one with `-XX:+UseSerialGC`, `UseParallelGC`, `UseG1GC`, `UseShenandoahGC`, `UseZGC` (with `-XX:+ZGenerational` on JDK 21), or `UseEpsilonGC`. The default is G1, or Serial on a machine with one processor. The choice changes only what the beans report: every collection is the same single step. With `UseEpsilonGC` nothing is ever collected.
- Objects allocated since the last collection are counted in the young-object pool, and objects surviving a collection are counted in the old-object pool. `getCollectionCount` increases with each collection of the whole heap, as after `System.gc()` on a real JVM. Collections of the new objects alone do not occur. `getCollectionTime` is always 0, and the pools outside the heap report 0 bytes used.
- A program is notified when a collection ends (`GarbageCollectionNotificationInfo`) and when a usage threshold is exceeded (`MemoryNotificationInfo`), with the names, actions, causes, counts, and order of a real JVM. Each collector's `getLastGcInfo` returns its last collection. A collection takes no time here, so its duration is 0.
- Notifications come from the daemon thread `Notification Thread`, as in HotSpot. A real JVM always has that thread; here it starts when the program first adds a listener, so it is missing from thread dumps before that.
- Usage thresholds are checked when they are set and after each collection. In a real JVM, G1, Shenandoah, and ZGC also check them when a large object is allocated. Shenandoah always reports four pauses; in a real JVM, it skips some when there is nothing to move.
- When the heap is full, the cause is the usual one for the chosen collector, such as `Allocation Failure`. Other causes, such as `G1 Humongous Allocation`, do not occur.
- The programs `Pools` and `CollectionNotices` print the same output as real JDK 21 and JDK 25: the first with each of these collectors, and the second with Serial, Parallel, and G1 (and with ZGC on JDK 21).

**Limits**

- Some objects created by the JVM itself (`Class` objects, byte arrays from reads) count toward usage but never fail.
- Metaspace has no limit, nor does memory outside the heap apart from the JDK's own count of direct buffers.
- A continuation that resumes does not check for room on the stack.

**Jar and zip**

- Each zlib compression or expansion call is one step that reads all its input; the output is stored byte by byte.
- The `java` command's pre-JVM check on a jar is not modelled, so an invalid jar file gives a different error message.

In the code: `crates/jvm/src/jvm/mod.rs`, `crates/jvm/src/jvm/thread.rs`, `crates/jvm/src/jvm/heap.rs`, `src/os/monitors.rs`, `src/os/jvm_process.rs`, `crates/jvm/src/jvm/native/mod.rs`, `crates/jvm/src/jvm/native/invoke.rs`, `crates/jvm/src/jvm/resolve.rs`, `crates/jvm/src/jvm/loaders.rs`,
`crates/jvm/src/jvm/modules.rs`, `crates/jvm/src/jvm/collect.rs`, `crates/jvm/src/jvm/continuations.rs`, `crates/jvm/src/jvm/limits.rs`, `crates/jvm/src/jvm/layout.rs`, `crates/jvm/src/jvm/nulls.rs`,
`crates/jvm/src/jvm/version.rs`, `crates/base/src/zip/deflate.rs`, `crates/base/src/zip/inflate.rs`.
