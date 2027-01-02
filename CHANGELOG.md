# Changes

## 0.134.0, 2 January 2027

- **A write to the end of a file on Windows, asked about:** `changes file` and a write done in parts take the file's end as the place of a write that Windows' JDK makes with the last offset; such a point stopped the run with an overflow since counts are checked.
- **Host passthrough, closing a listener:** Closing a listening socket on the host no longer waits for ever when the system has no file left to wake the thread that accepts connections with; the wake-up is repeated until that thread has ended.
- **Host passthrough, free space and access rights:** The free space of a file system and whether a file may be read, written or run are asked of the system itself (`statvfs`, `access`). Before, the output of `df` and `id` was read, which failed for file systems and paths with unusual names, and answered by the file's mode alone.
- **Host passthrough, a bound socket:** A stream socket that the program has bound on the host accepts nobody before the program listens: a connection from outside is refused until then, as on a real system. Before, the host's socket listened from the bind on, and connections made before the program's `listen` were handed to it afterwards.
- **WebAssembly module:** The code that shows the state is compiled once instead of twice for every type of the state, which makes the module 0.3 MB smaller (5 % compressed). `state()` gives the same as before.
- **Going back after single steps:** After a single step that left a thread in the middle of an instruction of several steps, at a breakpoint, going back could show a place some steps later than the right one, and the right one only at the next try. Fixed.
- **Objects in long runs:** A run no longer stops after 4 billion objects were made, and a garbage collection no longer takes longer the more objects the run has ever made. The JVM's list of objects is packed at a collection when most of it is of objects that have gone; an object's identity hash, its name in a script (`keep`, `first`) and what is noted of it to find races stay those of the same object. Runs, recordings and identity hashes are unchanged.
- **Counts in long runs:** A count that has no room left now stops the run where it is instead of beginning again at nothing (`overflow-checks` in the release build; sockets, packets, threads and files say so by name). The addresses of freed upcall stubs are given out again, but for the last 1,024 freed, so a program that makes and frees stubs no longer stops at 65,536 of them.
- **Final fields set by reflection on JDK 28:** `--illegal-final-field-mutation` and `--enable-final-field-mutation` are accepted on JDK 28, so a program can choose whether setting a final field by reflection warns, prints a trace, is refused or passes without a word. Without them the JDK's warning is printed, as before.
- **Options of `java`:** `-XX:DisableIntrinsic=` takes several names separated by commas, and HotSpot accepts it only after `-XX:+UnlockDiagnosticVMOptions`, as a real one does; OpenJ9 ignores it. `-Xlog:disable` and `-Xlog:TAGS=off` are accepted on HotSpot for a few tags. On JDK 28, a process can start a JVM with `--finalization enabled` in two words, which earlier versions refuse. On JDK 28, the options for the flattening of value objects are accepted either way, except that `-XX:+UseNullableNonAtomicValueFlattening` and `-XX:+UseNullFreeNonAtomicValueFlattening` are refused as not modelled.
- **Fields that cannot hold `null` on JDK 28:** With `--enable-preview`, a field marked with the JDK's internal annotation `@NullRestricted` throws `NullPointerException` when `null` is stored in it by `putfield`, reflection, a `VarHandle`, or a method handle, with HotSpot's messages, in interpreted and compiled code. Since 0.133.0, loading such a class stopped the run. With the annotation on a primitive field, or in a class file without previews, loading throws `ClassFormatError` with HotSpot's message. A static field with the annotation stops the run with an error that says so.
- **Datagrams to the machine itself:** A datagram that a program sends to its own machine is at the receiving socket as soon as the send returns, as on a real kernel, and so is the answer that nobody has the port. Previously, a receive that does not wait found nothing right after the send, and the datagram only arrived once the receiver had asked in vain or nothing else could happen. A run with the network held, a link to itself that takes time, and datagrams to a group are as before. Saved scripts of programs that send datagrams to their own machine step differently: the arrival is now the step right after the send.
- **Stack traces and stack walks in long runs:** Reading the stack trace of an exception no longer leaves something behind for every different stack that an exception was thrown from, and neither does a `StackWalker` with OpenJ9's own class library for every different stack that it walks, or on Android for every walk. A program that throws or walks from ever new stacks, such as recursion of changing depth, made the emulator's own memory grow with each one.

## 0.133.0, 2 January 2027

- **Host passthrough on Linux and macOS:** Setting a file's modification time by its path no longer opens the file, which gave up the locks that the program held on it and failed for a file that its owner may not read or write. A read or write that a signal interrupted is repeated, as the JDK does. A signal to a process reports why it failed (`EPERM`, `EINVAL`, `ESRCH`), and needs no `kill` program. Twelve more errors of the system have their names and words, `EDQUOT` and `ESTALE` among them; they were reported as `EIO`.
- **Ports for connections on Linux:** A `connect` without a bound port takes any port that has no connection from the same address to the same place, as Linux does: connections to different places share ports, and between loopback addresses a port that rests after a close (`TIME_WAIT`) is taken again after a second. Previously, each connection needed a port of its own that didn't rest, so a program that opened and closed about 28,000 connections within a minute got a `BindException`. When no port is left, `connect` now fails with `EADDRNOTAVAIL` ("Cannot assign requested address") on Linux, not `EADDRINUSE`.
- **Fields that cannot hold `null` on JDK 28:** A class with a field marked with the JDK's internal annotation `@NullRestricted` now stops the run when it is loaded, with an error that names the field. Previously, it ran, and a `null` stored in the field did not throw as it does on HotSpot. With the annotation on a primitive field, or in a class file without previews, loading throws `ClassFormatError` with HotSpot's message.
- **Interned strings in long runs:** A String that only `String.intern` had made the one of its text stayed for as long as the program ran. Now it goes at a garbage collection when nothing else refers to it, as in a real JVM; the constants of classes stay.
- **Freed off-heap memory in long runs:** A freed block outside the heap kept its record and its memory until the machine ran out of addresses, so a program that uses direct buffers, datagram sockets or selectors took more of the host's memory with each one: 600,000 records after 1.2 billion steps. Now the last 4,096 freed blocks stay known, and older ones are forgotten at the next garbage collection. An access to a forgotten block is reported as `out of bounds`, in no block.
- **A smaller WebAssembly module:** The published `determino-js` module is built with a profile of its own, `wasm`: the JVM and the memory models for speed as before, everything else for size. It is 14.6 MB instead of 19.5 MB (5.0 MB instead of 6.2 MB compressed), and runs programs as fast as before within what could be measured. `PROFILE=wasm sh js/build.sh` builds it.
- **Direct calls in an interface's code:** An `invokespecial` in an interface's method checks that the object is of that interface, and throws `IllegalAccessError` with the JVM's words if it isn't. Only hand-written bytecode can make such a call.
- **Programs that keep many `Thread` objects:** A thread's end, `notifyAll` and a list of all threads no longer take longer the more `Thread` objects there are. A program that started 8,000 threads and kept their objects ran about 2.5 times as long as it does now.
- **Threads named by a script or a debugger:** Asking about a thread that has ended and left the state (its frames, a call in it, a point, its profile) now gives an answer or an error that says so. Previously, some of these calls failed with a panic.
- **Options on Android:** A machine that runs Android's runtime takes the options that `dalvikvm` has and that are modelled (`-D`, `-Xmx`, `-Xms`, `-Xss`, `-Xint`, and `-ea` and the like, which turn nothing on), and refuses every other one. Before, it took HotSpot's. A property given with `-D` is now seen by the program.
- **Datagram sockets on Linux:** A shutdown of a socket that is connected to nobody fails with `ENOTCONN` and still takes effect: a thread that waits to receive there wakes with no bytes and no sender, and a send fails with `EPIPE`.
- **A connection that is reset between two machines:** When a program closes a connection in a way that resets it, and the other end is on another machine, only as much of what it had sent can still arrive as that end had room for at the time. Before, as much as that end's whole buffer could arrive if its reader read in between.

## 0.132.0, 2 January 2027

- **Android:** A machine can run Android 17's runtime (ART) with Android's own class library, from the files of a system image that you provide: `World.java("main.jar", "Main", jdk="DIRECTORY", jvm="art")`. Programs are jars with DEX files. The threads, monitors, memory accesses and optimizing compiler are ART's, on x86-64 and 64-bit ARM. See [Android](docs/reference/emulated/android.md).
- **Datagrams on Linux:** Sending to port 0 fails with `EINVAL`, and `accept` on a datagram socket fails with `EOPNOTSUPP`.
- **Socket options on Linux:** The options of IPv4, IPv6, TCP and the socket itself are rounded, limited or refused as Linux does.
- **Multicast on Linux:** A socket that joined no group receives a group's datagrams if another socket of the machine joined it, unless `IP_MULTICAST_ALL` or `IPV6_MULTICAST_ALL` is 0. A socket bound to 127.0.0.1 can send to a group.
- **Unix domain sockets on Linux:** A socket knows the path of its peer as soon as it has connected.
- **Urgent data on Linux:** A program can read the urgent byte on its own, apart from the stream.
- **Race detection in programs that start many threads** no longer takes more and more memory and time. The detector kept a clock entry for every thread that had ever started; a new thread now reuses the entry of an ended one if everything that thread did happened before the new one started.

## 0.131.0, 2 January 2027

- **Short runs** cost far less: a run that stops at its step limit after fewer than 100,000 steps no longer searches the heap for threads that wait forever. That took about 3 ms after each run, however short. Longer runs and runs that end `idle` still report such threads.
- **Final fields on `jam`:** The end of a constructor now freezes only the `final` fields that its class declares, in that object, and what they lead to. Previously, it also covered every other object that the thread had stored to, so an object left for another thread by a plain store looked safe if any constructor of a class with `final` fields ended in between.
- **Speed on `views` and `jam`:** programs run several times faster on these memory models. A program of some hundred thousand steps that took ten seconds takes about three.
- **Ended threads:** A thread that has ended leaves the state of its process and of the memory model. Only the last 256 to 511 of them are still listed, so a server that starts a thread for each request can run for days. In the saved state, `threads` is an object with a thread's number as the key. Processor time and allocated bytes of the process still count all threads.
- **Consecutive runs:** A run now [continues where the previous one stopped](docs/guides/run-policy.md#consecutive-runs), including within a thread's turn. Previously, each run started with the first thread, so a loop of short runs, or a breakpoint or logpoint in a busy loop, could keep all other threads from ever running. Scripts that run a world in several parts can take different steps than before.
- **Breakpoints hit twice:** A breakpoint on a call that first initializes a class is no longer reported again when the run also stops inside the initializer. In debuggers that connect over JDWP, a breakpoint is no longer reported again for a thread that stayed there while another thread ran.
- **Observing a world for long** no longer takes more and more memory. `observe` kept the last store to each field of every object and where the object was made, even after the object had been garbage collected. Now these go with the object.
- **The check for a busy-waiting thread** at the end of a long run that reached its step limit stops as soon as the thread creates an object. Such a thread is not busy-waiting.

## 0.130.0, 2 January 2027

- **Host passthrough:** `World.java(..., os="host-passthrough")` replaces `World.real_java(...)`. This mode is now called host passthrough instead of the real world. The default remains `os="emulated"`. Options that configure the emulated system, such as `disk` or `user`, are rejected in host-passthrough mode.
- **Renamed fields in world state:** `outside` is now `runtime`, and `real` is now `passthrough_machine`. The machine representing the host's peers is now `external` instead of `outside`. In Rust, the `outside` module is now `host`. Saved worlds from earlier versions cannot be loaded.
- **`VarHandle` array element access in compiled code:** C2-compiled code previously skipped the array type check, allowing an `int[]` handle to read or overwrite a `byte[]`. It now throws `ClassCastException`, matching a real JVM.
- **Counted loops in compiled code:** C2 recognises more counted loops than the model previously did, including loops with a field limit (such as `i < size`), loops using `!=`, and loops that update the counter in the condition (such as `n-- > 0`). The model can now unroll these loops and run them without a safepoint poll.
- **Final fields:** In HotSpot-compiled code, a constructor now ends with a store barrier only if it stores to a `final` field itself (or, on POWER, a `volatile` field). Previously, every constructor of a class containing such a field emitted the barrier, which prevented the model from reproducing some unsafe publication outcomes on ARM, RISC-V, and POWER.
- **Versions:** `getManagementSpecVersion()` now returns `3.0` on JDK 17 and `5.0` on JDK 28. For OpenJ9, `java.vm.version` now matches the JDK in use.
- **Ports in `TIME_WAIT`:** Each OS now handles the port of a closed connection according to its own rules. On Linux, another socket can bind to the port only if both the old and new sockets have `SO_REUSEADDR`. On macOS, setting `SO_REUSEADDR` on the new socket is enough. Reconnecting from that port to the same address fails for 30 seconds on macOS and 120 seconds on Windows.
- **Directory watching:** When more changes occurred than Linux queues for a program and the program read only part of them, the emulated system could report lost events twice. It now reports them once, matching Linux.
- **Long runs on ARM, RISC-V, POWER, `views`, and `jam`:** A program that performs stores for hours without allocating no longer consumes unbounded host memory. These memory models retain older values for threads that may still read them, so a run now [settles](docs/reference/emulated/memory.md#settling) automatically after 262,144 stores unless it holds a thread. Runs also no longer have a limit on the total number of stores.
- **Programs that start many threads or throw many exceptions:** Previously, each started thread, printed stack trace, and stack walk left internal methods behind, and finished threads were still inspected on every round. This caused memory use to grow and made a program that had started 20,000 threads run several times slower than at the start.
- **Programs that allocate for a long time:** The JVM model kept a record for each part of the Java heap it had ever used, even after everything in that part was collected. In one long run, this added about 100 MB for every 900,000 rounds of the program.
- **Lock order inversions:** An inversion could go unreported if the same thread took the same two locks again after the other thread had ended.
- **Expressions:** The `variables` argument to `evaluate` can now reference a frame slot directly: `Slot(1, "Ljava/lang/String;")` in Python, or `{ slot: 1, descriptor: "Ljava/lang/String;" }` in JavaScript. This lets you name local variables in methods compiled without debug information, such as JDK methods. In JavaScript, a variable can now also be an object from the program.
- **Repeated backward stepping:** After the first step back, the history caches snapshots of the world near that point so subsequent steps replay only a short segment of the run. In a 30-million-step run, each additional step back by a line now takes about 2 ms instead of 1.5 s.
- **No step limit:** Pass `max_steps=None` in Python, `noStepLimit()` in Java, or `maxSteps: Infinity` in JavaScript to run without a step limit. `determino-java` has no step limit unless you pass `--max-steps`.
- **Step limit in JavaScript:** `run` and `tryRace` now default to 1 billion steps, matching Python and Java. Previously they stopped after 100 million steps.
- **Documentation headings:** Headings now state their full subject. Existing links to sections of earlier versions may need updating.
- **Performance on ARM and RISC-V:** On the 64-bit ARM and RISC-V memory models, a program that repeatedly stores to one field and loads an adjacent field no longer slows down over time. One such program dropped from over eight minutes to 17 seconds.
- **`umask`:** A scripted process can set its file mode creation mask via `ScriptedProcess.umask` in Python and `Act.umask` in Java. Child processes inherit the mask.
- **Receiving data:** In Python, `File.receive` and `receive_from` now accept `peek=True` (to leave data in the buffer for the next call) and `wait=False` (to raise `BlockingIOError` instead of blocking). Java provides `Act.receive`.
- **Anonymous files:** On Linux, `ScriptedProcess.memory_file()` creates an anonymous memory file using `memfd_create` semantics. Java provides `Act.memoryFile`.
- **Extended attributes:** A scripted process can list, read, set, and remove a file's extended attributes by path using `attributes`, `get_attribute`, `set_attribute`, and `remove_attribute` in Python, and the corresponding acts in Java. On Linux, the kernel now validates the attribute name prefix.

## 0.129.0, 2 January 2027

- **Lock order:** A lock inversion is now detected when a thread acquires the locks both before and after starting the other thread. Previously, only the first acquisition counted, and the inversion was omitted from the report.
- **Sockets on Linux:** Calling `connect` again after a failed attempt starts a new attempt. Calling `shutdown` during a connection attempt cancels it, and the waiting call fails with `ECONNRESET`. Calling `connect` on a socket whose connection was reset fails with `EISCONN`. After a failed attempt, the socket still reports the port it had, and `listen` fails with `EINVAL`. After a reset, only data the receiver had room for can still arrive.
- **Datagram sockets:** When several sockets share a port, datagrams go to the socket bound last. Previously, they went to the socket created last.
- **IPv6 multicast on Linux:** Joining or leaving an IPv6 group and blocking or unblocking a sender now work, and datagrams sent to the group are delivered. Previously, joining an IPv6 group stopped the run.
- **kqueue on macOS:** Closing a file descriptor removes its kqueue entries, even if a duplicate descriptor keeps the file open.
- **Data races:** A volatile or acquire load that reads an older value is no longer ordered after newer stores. Data races that occur only with such a load are now reported.
- **Old class files:** For class files before version 50, HotSpot's verifier gives an exception handler only the local variables from before the throwing instruction. Previously, it also included those from after the instruction, causing some valid classes to be rejected. Classes that pass are no longer re-checked against OpenJ9's stricter rules.
- **Missing classes:** If a lambda, method reference, or `switch` over types names a missing class, it now throws `NoClassDefFoundError` the first time it runs, matching HotSpot and OpenJ9. Previously, in worlds created from Python, Java, or Rust, this error occurred later or not at all. `determino-java` already behaved this way.
- **Calls to `super`:** When `invokespecial` names a class above the direct superclass (as generated code can do), the call now resolves to a default method inherited by the direct superclass from an interface. Previously, it ran the method on the named class.
- **Inlining:** Matching HotSpot, C2 no longer inlines methods larger than 325 bytes of bytecode (175 bytes on POWER, s390x, and ARMv7).

## 0.128.0, 1 January 2027

- **Compiled code:** As in HotSpot 21 and 25, C1 now inlines an interface call only when a single class implements the interface, counting abstract classes and classes that are only loaded. Previously, it also inlined when all implementing classes had the same method, so a field loaded before the call was not reloaded after it.
- **Loops in compiled code:** A loop whose counter is not stepped on every iteration always has a safepoint poll. With a second test of the counter, C2's model could omit the poll, leaving a garbage collection waiting forever for that thread.
- **Method handles:** Calling `findConstructor` on an abstract class returns a handle that throws `InstantiationException` when invoked. Calling it on an interface throws `NoSuchMethodException`. Previously, both threw `IllegalAccessException`.
- **Records:** `RecordComponent.getAccessor` always returns the accessor. Previously, with a seed, it could return a bridge method with the same name.
- **Lambdas:** A lambda that captures a variable whose class the code cannot access, such as a `var` of another package's package-private class, now fails with `IllegalAccessError`.
- **Reflection on JDK 17:** Caller-sensitive methods such as `Class.forName` and `MethodHandles.lookup` now see the class that called `Method.invoke`. Previously, they saw a class in the JDK's reflection code, so `Class.forName` did not find the program's classes.
- **Interrupts on Semeru:** `System.gc()` and `System.runFinalization()` no longer clear the thread's interrupt status.
- **Native memory:** Blocks of 4 GB or more now keep their full size. Freeing a zero-byte block, such as one returned by `malloc(0)`, is no longer reported as a double free.
- **Socket options:** On macOS and Windows, `IP_DONTFRAGMENT` no longer changes the time-to-live of multicast datagrams. On Linux, a TCP socket keeps only the upper six bits of `IP_TOS`.
- **File lists:** Each entry in `machine.list_files` (`listFiles`) now includes the owning `user` and `group`. An owner change that has not been synced no longer counts as durable.

## 0.127.0, 1 January 2027

- **Step limit:** `run` and similar calls now stop after 1 billion steps by default (about half a minute), up from 100 million. A JUnit run of three small tests takes 116 million steps.
- **World files:** Duplicate keys in an object are now an error; previously, the last key won. A machine without a `seed` no longer inherits a `seed` set on another machine in the file.
- **WebAssembly:** Reading a file at an offset of 4 GB or more now detects end of file; previously, the upper bits of the offset were lost, and writes there modified the wrong location. Files over 1 GiB stop the run with a message.
- **Keepalive:** `SO_KEEPALIVE` now takes effect. If the peer loses power or becomes unreachable, an idle connection with this option ends with a reset or timeout after the system or socket keepalive intervals (`TCP_KEEPIDLE`, `TCP_KEEPINTERVAL`, `TCP_KEEPCOUNT`). Without `SO_KEEPALIVE`, a reader waits indefinitely.
- **Pipes on JDK 17:** On a non-blocking `Pipe`, reading when empty or writing when full now returns 0. Closing or interrupting a blocked read now throws the JDK's own exceptions. Previously, both cases threw an `IOException` with the kernel's message.
- **Compiled code:** On x86, the barrier after a volatile store is no longer removed before a subsequent monitor entry, matching HotSpot 21 and 25, so a plain load between them cannot move before the store. C2 now also treats final fields of records and atomic field updaters as constants when the enclosing object is constant.
- **Compiled code:** C1 now compiles methods that create capturing lambdas. Creating one counts as a call, matching HotSpot 21 and 25, so C1 reloads fields after it.
- **Halted threads:** When a thread requests another thread's stack trace, stops it, or suspends it, it now sees all of that thread's earlier stores. Previously, those stores could still sit in a store buffer on x86 or be in flight on ARM and POWER.
- **Very long runs on ARM and POWER:** These two memory models number every store in a run, to keep track of which stores each thread has seen. After about 2 billion stores on ARM, or 4 billion stores and barriers on POWER, the numbers run out, and the run now stops with an error that says so. This is a limit on a run's length and has nothing to do with running out of memory. The other memory models have no such limit.
- **Points:** Every point now has a text form that parses back to the same point. New forms: `"place Till.balance"` (any step at a field), `"text write fd 4"`, `"machine 1 outputs ready"`, `"source com/acme/Till.java:12"`, and [quoted text](docs/reference/points-and-steps.md) where leading or trailing spaces matter.
- **Points:** `"parks"`, `"unparks worker"`, `"interrupts worker"`, and `"starts worker"` match before a thread parks, or before it unparks, interrupts, or starts another thread.
- **Access logs (Java, JavaScript):** An unknown access kind, such as `"stores Till.balance"`, is now an error, matching Python. Previously, it produced an empty log.
- **Java expressions:** `super.method()` is now supported. `super.field` now reads the superclass's field when a subclass declares a field with the same name; previously, it read the subclass's field.
- **JDWP:** Requesting a class's `Class` object from a debugger no longer allocates it on the program's heap.
- **Users:** Programs now run as an unprivileged user (UID 1000, or 501 on macOS) instead of a privileged user. File permissions apply to owner, group, and others, as on a real system. Use the `user` setting to choose another UID (`user=0` is root).
- **Creating files in `/`:** Because `/` belongs to root, creating a file or directory there (for example, `Files.createDirectory(Path.of("/data"))`) now fails with "Permission denied" (`EACCES`, or `AccessDeniedException` in Java). Use a relative path, create the directory from the script before the program starts, set `working_directory`, or run as root with `user=0`.
- **File owners:** Every file now stores an owner and a group alongside its permissions. `Files.setOwner` and the `posix` and `unix` attributes update them where the kernel allows; previously, every change failed.
- **Files:** Programs now start in `/app` (`C:\app` on Windows), where the program's files live, instead of `/`. Relative paths such as `data/log` now resolve to `/app/data/log`. Use `working_directory` to select another starting directory. The home directory is `/home/user`.
- **Lost updates:** A constructor store is no longer reported as coming between another thread's load and store unless that thread already had the object.

## 0.126.0, 1 January 2027

- **Java expressions** in watches, breakpoint conditions, and scripts are now [compiled by a real Java compiler](docs/guides/debugger.md#evaluate-a-java-expression) and run as bytecode. All Java expression forms work, including lambdas, generic methods, arrays, `switch`, and anonymous classes. Names, overloads, and conversions resolve as they do in the program, and expressions can access private members of other classes.
- **Java expressions require the Eclipse compiler for Java**, which determino does not bundle. Download the jar and set `DETERMINO_ECJ` to its path, or pass it to `determino.use_expression_compiler(jar)` (Java: `World.useExpressionCompiler(path)`, JavaScript: `useExpressionCompiler(bytes)`). Without it, evaluating an expression fails with a message containing the download address.
- **Java expressions follow Java typing:** accessing a subclass field requires a cast, such as `((Special) next).own`. Errors report the compiler and JVM messages directly.
- **JavaScript:** `thread.detachCall(value)` runs a call on its own thread, matching Python and Java.
- **Debug adapter:** a single bad request no longer terminates the debugger. A malformed message closes the connection with the reason, leaving the program available for the next client. Requests sent before `launch`, or requests that would move a running program, are refused. Frame and variable IDs are not reused after a step, so a stale request cannot read or modify a different variable.
- **JDWP:** Values sent by a debugger are now validated. Wrong object types, fields from another class, breakpoints outside a method's code, hit counts below 1, and commands for a thread that is not stopped are rejected with the protocol's error code, leaving state unchanged.
- **JDWP:** Debuggers can attach sequentially on the same port. Connections that do not start with the handshake, or that send a packet with an invalid length, are closed. `HoldEvents`, `ReleaseEvents`, and `AllModules` now work.
- **Interleaving report:** `world.report("interleaving", places=[...])` lists a run's lock, wait, park, and thread operations in step order, together with loads and stores to the specified places.
- **Evicted pages:** the `evict m/n/p` step drops the kernel's cached copy of a page that the drive refused. Programs then read the old contents back from disk, matching what can happen on real Linux after a failed `fsync`.
- **Real files:** file locks are now acquired on the host machine. Previously, `FileChannel.lock` and `tryLock` on a real file always succeeded, even when another process held the lock.
- **Real network:** fixed a bug where the first data from a new connection could be lost when several connections arrived at once.
- **Recordings** of runs using real files and connections now replay in builds for other platforms, including WebAssembly. Recordings from earlier versions do not replay.
- **Files:** `machine.files.replace` now keeps open files alive, matching deletion semantics, and files placed on disk become visible to programs that mapped or watch them. It no longer syncs the entire disk.
- **Power failures:** a synced file preserves its modification time. On ext4, the first `close` of a truncated file writes it out, even if it was previously empty.
- **Network failures:** data received while its acknowledgement cannot return stays in the sender's buffer, and the connection times out. Cutting a link starts that timeout. Closing a connection that reaches a restarted machine triggers a reset, and incomplete connections are removed from the listener's queue.
- **Emulated Linux:** a socket bound to the loopback address can no longer connect to another machine, and an `epoll` instance can no longer watch itself.
- **`SO_REUSEPORT`:** on emulated Linux, any listener on a shared port can accept a connection, selected with `arrive M/S/N`. Previously, all connections went to the first listener.
- **ARM:** on processors without atomic instructions, C1's compare-and-set no longer emits a leading barrier.
- **Signals:** a JVM now survives `SIGQUIT`, `SIGPIPE`, and `SIGXFSZ`, matching a real JVM. Sending a stop signal such as `SIGSTOP` returns an error instead of terminating the process. Signal 0 only checks whether the process exists.
- **Garbage collection:** with HotSpot, a `long` or `double` variable no longer keeps alive an object previously referenced by its second slot.
- **History:** steps that fail with an error, such as invalid native memory accesses, are now recorded in the session history.
- **Timelines and profiles** now work immediately after a manual change; previously, they failed until the next step.
- **Recordings:** After a manual change mid-run, the recorded history can still navigate back to the start and forward again.
- **Origins:** when part of a filled range is overwritten, the origin of a value reports the most recent store to it.
- **Points:** passing an unknown step kind to `place(name, kind)` now raises an error. Previously, it silently failed to match.
- **Random numbers:** `SecureRandom` now uses the JDK's own providers, reading the machine's `/dev/random` and `/dev/urandom`. A seeded `SHA1PRNG` produces the same sequence as a real JVM, and `getAlgorithm`, `generateSeed`, `reseed`, and `toString` all work.
- **Huge arrays:** `Arrays.equals`, `Arrays.mismatch`, and `Unsafe.copyMemory` now handle sizes over 2 GB accurately. Previously, two differing arrays could compare as equal.
- **Floating point:** `Math.fma`, `Math.rint`, `Float.float16ToFloat`, and `Float.floatToFloat16` now return the same NaN values as real HotSpot or OpenJ9 on x86-64.
- **Reflection:** with HotSpot, `Method.invoke` (via native code) and `Array.get` return a fresh wrapper object instead of a cached one. `invoke` also initializes the class before checking its arguments.
- **POWER:** with HotSpot, constructors of classes with a `volatile` field now end with a barrier, matching those with a `final` field. C1 also emits an `lwsync` after a volatile load.
- **Python:** Ctrl-C interrupts a long `run` with a `KeyboardInterrupt`, leaving the world at the step it reached.
- **Java:** interrupting the thread that runs a world ends the run with `Ended.Reason.INTERRUPTED`. The thread stays interrupted, and the world can continue.
- **Failed calls:** when process creation fails due to exhausted file descriptors, any pipes already created for it are closed.
- **Signals by name:** `sun.misc.Signal` now recognizes `PWR`, `STKFLT`, and `CLD` with HotSpot on Linux, `INFO` and `EMT` on macOS, and `IOT` with OpenJ9.
- **Steps:** `early` and `wake` are refused for a thread that is already waking.
- **Command line:** errors print as plain text with exit status 2, and writing to a closed pipe exits silently.
- **`epoll`:** if a file descriptor is closed and reused for another file while a duplicate keeps the first file open, `epoll` watches both files.
- **Datagrams:** "port unreachable" errors go only to the socket matching the datagram's source address. Injected datagrams generate no notification.
- **Windows files:** Closing a file opened with `DELETE_ON_CLOSE` removes the name it was opened by, even if the file has other names, and `WatchService` reports the deletion.
- **Locales:** With `LANG=de_DE.ISO-8859-15`, UTF-8 program arguments are now decoded as ISO-8859-15 (which includes the euro sign) instead of ISO-8859-1.
- **Errors instead of crashes:** referencing a non-existent thread or machine, or reading more than 1 GiB of memory at once, now raises an exception.
- **Class files:** Malformed class files are now rejected with each real JVM's own error instead of aborting the run. Checks cover constants, attributes, names, descriptors, code, and exception tables for every program class, including those loaded by the JVM from the class path.
- **Verification:** Class files older than version 50 are now verified by type inference across the bytecode, including `jsr` and `ret` subroutines.
- **Bootstrap methods:** An `invokedynamic` for a string concatenation, lambda, or record method with mismatched constants throws `BootstrapMethodError`, following the JDK's own checks.
- **Annotations:** Truncated or malformed annotations only affect programs that read them.
- **Calls:** Invoking an interface's private method on an object that does not implement that interface throws `IncompatibleClassChangeError`.
- **Arrays:** `new Missing[-1][2]` throws `NoClassDefFoundError` for the missing class rather than `NegativeArraySizeException`. On HotSpot, missing-class errors now name the array type when the instruction does.
- **Strings:** Passing a string to a class loader, a module, or a native method no longer interns it.
- **Hidden classes:** A lambda in a class whose name contains `+` now preserves that name unchanged.
- **Lambdas:** `LambdaMetafactory` now works for classes of the platform class loader, such as those of `java.sql`. A method reference returning the wrong type throws `ClassCastException`.
- **Agents:** Supplying invalid bytes for a new version of a class throws `ClassFormatError`.
- **OpenJ9:** `-XX:-BytecodeVerificationRemote` has no effect, matching a real Semeru JVM.

## 0.125.0, 1 January 2027

- **Clocks:** You can adjust each machine's clocks independently without running any thread. `machine.advance_clock(seconds)` advances both clocks, while `shift_wall_clock` and `set_wall_clock` change only the wall clock. Set `start_time="2028-02-29T23:59:50Z"` to pick a machine's starting time of day. Available in Python, Java, and JavaScript.
- **Pending events:** `world.pending_events()` lists sleeps, timeouts, and data in transit waiting on a clock. `world.advance_to_next_event()` [advances all clocks to the next event](docs/guides/several-machines.md#step-from-one-event-to-the-next).
- `world.advance_time(seconds)` advances every machine by the specified duration, including machines with a `pace`. If a thread is still running when the time is up, the call ends with reason `time`. Pass `drift={server: 100}` to make a machine's clocks run fast or slow during the advance.
- **Simulated servers:** `connection.send(data, delay=0.5)` schedules a delayed reply on the server's clock. A scripted process can wait with a timeout using `process.wait_on(watcher, seconds=1)`.
- **Renamed:** `machine.advance_time` is now `advance_clock`, `shift_clock` is now `shift_wall_clock`, and `machine.monotonic_time` is now `machine.clock.monotonic`.
- **Removed:** the `slew` step; use `drift` instead.
- **Points:** On x86 memory, `changes` now compares a store against the thread's own pending stores even when one overlaps only part of the value. Previously, it treated a partial store as covering the whole value, as did the access log and system calls reading arguments from memory.
- **Access log and stale loads:** A compare-and-set now records the value it observed (which on ARM and POWER may be older than the latest write), and records a store only when it succeeded.
- **Network:** An injected datagram now experiences its link latency instead of arriving immediately.
- **Power failures:** Data sent before a power failure now arrives on its original schedule; previously, it could be delayed by as long as the machine had been running. Analyses no longer confuse new threads with old ones that reused the same thread numbers.
- **Disk bandwidth:** Changing disk bandwidth no longer cancels an in-progress write.
- **Steps:** A step that cannot execute leaves the world unchanged. Multiple events due at the same instant produce a single `tick`. The maximum values of `tick`, `disk-latency`, and `disk-bandwidth` now round-trip cleanly through text.
- **Data races:** Detection now catches three previously missed cases:
  - A failed compare-and-set writes nothing and therefore establishes no ordering with other threads.
  - Processor-deferred accesses and monitor releases are tracked at their program points.
  - With `package=`, accesses to a class's objects are counted regardless of which thread performs them (as documented), and array element accesses are attributed to the array's element class.
- **Data races:** Accesses inside a static initializer can now race with a thread that does not wait for class initialization (such as a thread started by the initializer itself); previously, initializer accesses never reported races. Volatile accesses and compare-and-set operations in mapped files now establish ordering around them. Races on `Unsafe.allocateMemory` blocks are now reported as `memory@4096+8`.
- **Internal errors:** When a step fails with an internal error, the world now refuses further steps because its state is incomplete. Previously, Python and Java callers that caught the exception could continue running against the broken state.
- **Origins:** A failed compare-and-set is no longer reported as the writer of a value, even when it matches the value it would have written.
- **Class names starting with `L`** in the unnamed package are now parsed correctly from array types in the debugger, for hidden classes, and during method handle type resolution.
- **Compiled code:** `compile` and `compile_c1` now report instructions that received no native code and why, via `compiled.uncompiled` (Java: `jvm.uncompiled(method)`). Reasons include `unresolved` when the compiler does not know the referenced class, field, or method (unexecuted in C2; class not loaded in C1), and `branch never taken` for instructions behind a branch ruled out by the script. Scripts can use this to verify a method compiled completely before relying on it. `compile_c1` and JavaScript's `compileC1` now return the result, matching `compile`.
- **History:** Stepping backwards now lands on the exact target step, including inside a fence waiting on multiple stores, a wait spanned by multiple machines' clocks, or the delivery of multiple packets. A bounded run now stops at the exact step limit.
- **History:** A failed manual edit (such as `force_return` where the thread cannot return) leaves bookmarks and redo state unchanged. A bookmark placed between two manual edits restores the state between them.
- **History:** Output and class definitions are now also found when stepping one step at a time. Each printed occurrence is counted once.
- **History:** A search that yields no results now preserves the session's run policy.
- **Step numbers:** A notification ignored by the notified thread now counts as one step instead of two.
- **Sessions:** Sessions with an empty name pattern, and sessions read in small chunks, can now be loaded again.
- **Expressions:** A field that a thread cannot load yet because of its own pending partial store now displays the value the thread will load.
- **Reports:** `world.report("snapshot", places=["Till.balance"])` returns the current state of all threads (including call stacks and variables) and, for each specified place, its value in memory along with any different values each thread can load.

## 0.124.0, 1 January 2027

- **Renamed**, in Python, Java, and JavaScript: `compile_quickly` is `compile_c1`, `compile_variants` is `code_variants`, and `discard` is `discard_code`. Python's `determino.CHOICES` is `COMPILE_CHOICES`.
- **Removed** from Python: `determino.kept` (use `cached`), `keep_back_from` of a played server (use `hold_from`), and the hints for names from before 0.109.
- **Emulated Linux:** sockets have the receive and send timeouts `SO_RCVTIMEO` and `SO_SNDTIMEO`, and a seek to the end of a directory on ext4 returns the largest offset.

## 0.123.0, 1 January 2027

- **Performance:** volatile reads, `VarHandle` and `Unsafe` accesses, text conversions, message digests, and object and array allocations run on the interpreter's fast path with `plain` memory. Step counts are unchanged.
- **Floating point:** every operation gives bit-identical results on all hosts and in WebAssembly. [Two differences from real JVMs](docs/reference/limits.md#floating-point) are documented. With OpenJ9 and on JDK 17, `StrictMath.atan2` and `IEEEremainder` with two `NaN` arguments preserve the bits of the second, as real JVMs do. A run fails at its start if a library in the process, such as one compiled with `-ffast-math`, changed the processor's floating-point environment.
- **Saved worlds and sessions** open on machines where the same JDK build is in another directory: set `JAVA_HOME` to it.
- **Fixed:** saving a world failed with `key must be a string` after compiling a method, setting a memory pool threshold, or assigning latency or bandwidth to a link.

## 0.122.0, 1 January 2027

- **Speed:** `String.charAt` and `String.length` take a [step for each load](docs/reference/emulated/compiler.md#hotspots-intrinsics) of their Java code and none for the rest, as `String.equals` does: about 10 steps instead of 45. On `plain` memory the steps of a long `System.arraycopy` are done at once, and a short one takes less than half the time. Step numbers in existing scripts change.
- `StrictMath.max` and `min` have intrinsics, except for `long`, as in HotSpot.
- A run policy can give threads [random priorities](docs/guides/run-policy.md#give-threads-random-priorities): `Policy(threads="random-priority", seed=7)`. The runnable thread with the highest priority runs, including immediately when another thread wakes it, and at random points the running thread drops to the lowest priority. This is the method of probabilistic concurrency testing (PCT).
- In methods compiled without debug information, such as the JDK's, a call lists `this` and the parameters as `arg0`, `arg1` and so on among its local variables, with their values.
- **JavaScript:** `machine.compile`, `compileQuickly`, `compileVariants`, `discard` and `thread.compileLoop` [compile a method or loop](docs/guides/compiled-code.md), as in Python. `machine.code` and `disassemble` take a method's name without its descriptor when only one method has that name, and list the matching methods when several do.
- The **full-screen terminal view** is removed, with the options `--attach`, `--print`, `--keys`, `--size`, `--frames`, `--screen`, and `--line`. `determino -cp classes Main` starts the command-line [debugger](docs/guides/debugger.md). 0.121.0 is the last version with the full-screen view and the World view.
- **VS Code:** the World view and the commands to save and open a session are removed. Breakpoints, stepping forwards and backwards, per-thread memory, and the debug console stay. `save FILE` in the debug console writes a session, and `"session"` in `launch.json` [opens it](docs/guides/vs-code.md#save-and-share-a-session).
- **Debug Adapter Protocol:** determino's own requests, which began with `world`, are removed. `evaluate` with the context `repl` accepts all debugger commands.
- A client that attaches to `--serve` is stopped at the start of `main`, as documented, even without `stopOnEntry`.

## 0.121.0, 1 January 2027

- **Terminal debugger:** breakpoints can have a [condition or a message](docs/guides/debugger.md#set-breakpoints): `break Till.pay:6 if amount > 100`, `break Till.pay:6 log {amount}`. They also work in VS Code's debug console.
- A value that `set` or a script's `change` stored, or an object that they created, is [told as such](docs/guides/debugger.md#see-what-changed-and-who-changed-it): `the debugger or a script, after step 1248`, also in a history that is replayed. Before, `last-write` and `world.last_writer` named the thread that stored before. The `thread` of the answer is then `None`, and `null` in Java.
- **JavaScript:** `jvm.gcRootPath(object)` gives [what keeps an object](docs/guides/failures.md#find-what-keeps-a-class-loader) from being collected, as in Python and Java.
- **JavaScript:** `jvm.allocationSite(object)` tells who created an object. It and `jvm.lastWriter` return `{thread, step, shown}`, where `lastWriter` returned text, and with `history = true` they work without `observe()`.
- **JavaScript:** `jvm.nativeBlocks`, `jvm.nativeMemoryErrors` and `jvm.checkNativeMemory` [check off-heap memory](docs/guides/native-memory.md), as in Python and Java.
- `world.analyze` replays the history for `last_writer` and `allocation_site`, too, in steps that can show progress: `origins=True` in Python, `origins()` in Java, `origins: true` in JavaScript.
- **VS Code:** the World view has the pages CHANGES, with what the last command changed and who stored it, and FAULTS, with a button for each fault that can be injected now.

## 0.120.0, 1 January 2027

- **Reports:** `world.report(name)` in Python, Java and JavaScript, and `worldReport` in the debugger's protocol, give the findings of all analyses, the timeline or the profile of a run as [JSON with the same fields everywhere](docs/reference/reports.md). The terminal debugger and VS Code's World view show them on the new pages FINDINGS, TIMELINE and PROFILE.
- **World files:** `determino --world world.json` and `World.from_file` (`fromFile` in Java and JavaScript) start from [a JSON file](docs/reference/world-file.md) with a program, its options, environment and files. VS Code's launch configuration takes it as `worldFile`.
- **JDK 17:** `Thread.stop`, `suspend`, and `resume` [work](docs/reference/emulated/jvm.md#jdk-17) with HotSpot and OpenJ9. On x86, HotSpot 17 accepts `-XX:+UseBiasedLocking` and `-XX:+UseHeavyMonitors`. A new thread takes three more steps before its `run` method on JDK 17, so saved scripts with step numbers shift.
- **Files that are never closed:** after `System.gc()`, the JDK's cleaner closes the files that a program can no longer reach, as on a real JVM. Before, they stayed open. The call takes more steps if files are open.
- **Debugging protocol:** `jdb`, IntelliJ, and VS Code can now [break on method entry, method exit, and monitors, drop frames, return early, redefine classes](docs/reference/debugging-protocol.md#supported-debugger-features), and throw an exception into or interrupt a thread.
- **Stack traces of blocked threads:** in interpreted code, a thread waiting to enter a `synchronized` block has the line of the block's first instruction, as on a real HotSpot.
- **OpenJ9:** `Thread.stop` takes effect where a method begins, after a jump, or after a native method, as in OpenJ9's interpreter.
- The nightly [library programs](docs/software.md) also run on Semeru 25.
- `%` with an operand that is not a number gives the bits that a real JVM of the same version gives.
- **Long arrays** can be looked at from scripts: only the elements that are asked for are read. Java has `EmulatedObject.length()` and `elements(start, end)`, JavaScript `length` and `slice(start, end)`, and Python's `len` and slices do so by themselves.
- **Identity hashes** (`System.identityHashCode`, `Object.hashCode`, `Object.toString`) are spread over all their bits, as on a real JVM, and still the same in every run. They were 1, 2, 3 and so on, and a program that creates objects until a hash has certain low bits could loop forever.

## 0.119.0, 1 January 2027

- **Run policies:** `world.run(policy=determino.Policy(quantum=100, network="delayed"))` sets [what a run does wherever the script doesn't decide](docs/guides/run-policy.md): thread order (round-robin or random), quantum, thread priorities, when network data arrives, or randomness in single parts. `world.policy` sets it for all runs of a world. Also in Java and JavaScript, as `policy` in the debugger, and as `determino-java --policy`.
- `run(turn=N)` is now `run(policy=determino.Policy(quantum=N))`, and `determino-java --turn N` is `--policy quantum=N`. `chaos=SEED` stays as a short form.
- **JDK 28:** programs with value classes (`--enable-preview`) can be [compiled by C1 and C2](docs/reference/emulated/jvm.md#jdk-28-early-access).
- `HotSpotDiagnosticMXBean` has the options `SoftMaxHeapSize`, which a program can set up to the maximum size of the heap, and `G1HeapRegionSize`.
- **JDK 17 on RISC-V:** the `riscv` memory models were [compared with the sources](docs/reference/emulated/memory.md#riscv) of OpenJDK's RISC-V port of 17.

## 0.118.0, 1 January 2027

- **Unpaired calls:** `world.unpaired_calls(acquire, release)` (`unpairedCalls` in Java and JavaScript, `unpaired-calls` in the debugger) [lists the calls of one method without the other](docs/guides/tests.md#find-calls-that-are-not-paired), such as a connection that is not given back to its pool, or given back twice.
- **Unsynced output:** `world.unsynced_outputs()` (`unsyncedOutputs()` in Java and JavaScript, `unsynced-outputs` in the debugger) [lists what a thread sent or printed](docs/guides/power-cuts.md#find-output-that-comes-too-early) after it changed a file, while a power failure would still have undone that change.
- **Missed notifications:** when a run ends with a waiting thread, the stop reason notes if the last `notify` occurred before the wait began. `world.missed_notifications()` (`missedNotifications()` in Java and JavaScript, `missed-notifications` in the debugger) [lists such threads](docs/guides/tests.md#find-missed-notifications), also for `Condition.signal`.
- **Lock order inversions:** `world.lock_order_inversions()` (`lockOrderInversions()` in Java and JavaScript, `lock-order-inversions` in the debugger) lists [threads that acquire the same locks in different orders](docs/guides/tests.md#find-lock-order-inversions) and can deadlock, even in a run that did not deadlock.
- **Long runs:** a run can allocate more than 4 GB in total. Garbage collection now [frees the memory](docs/reference/emulated/jvm.md#collection) of collected objects, so a long run uses roughly the memory retained by the program. Objects and native allocations share a 32 GB address space, and addresses of collected objects are reused once that space is exhausted. Step counts are unchanged.
- **Huge arrays:** memory that a program has not written to takes almost no space. `new long[Integer.MAX_VALUE - 2]` works with a matching `-Xmx`, also in WebAssembly, so code that computes indices and offsets can be tested with arrays of that size.
- A copy of a world shares the lists of objects with its original.
- `World.state` gives a JVM's `objects` as a JSON object keyed by each object's number, because collected objects are no longer present, and a process's `memory/space/own` as `bytes` and `pages`. Any part with named fields includes all of them, regardless of count.
- Sessions and worlds saved by an earlier version cannot be loaded.
- The [JavaScript library](js/README.md) is distributed as a release archive that can be installed directly with `npm install`. It has TypeScript types. In Node.js, `load()` finds the WebAssembly file, `readJdk()` reads a JDK, and `readClasses(directory)` reads compiled classes.
- The World view in [VS Code](docs/guides/vs-code.md#the-world-view) has tabs for the heap, compiler, operating system, disk, network, classes, and clock, highlighting the lines changed by the last step.
- The README and the packages describe determino in the same words.
- `pip install determino` installs from [PyPI](https://pypi.org/project/determino/), which has only some of the versions, the first of them 0.117.0.
- `scripts/library_programs.py --twice` runs each program a second time in determino, and compares the output and the number of steps of the two runs. The nightly workflow does it on JDK 21.

## 0.117.0, 1 January 2027

- **Leaked files:** `world.leaked_files()` (`leakedFiles()` in Java and JavaScript, `leaked-files` in the debugger) lists [the files, sockets, and selectors that the program can no longer close](docs/guides/tests.md#find-files-and-connections-that-are-never-closed), each with the stack that opened it.
- `world.analyze(races=, potential_races=, stale_loads=, leaked_files=, access_log=)` (also in Java and JavaScript) replays the history [in parts](docs/guides/tests.md#show-the-progress-of-a-long-analysis), so callers can show progress, cancel early, and collect several analyses in one replay.
- `determino.Schedule` scripts a thread order step by step and [exports it to run on a real JVM](docs/guides/export-schedule.md): as one Java file that steers the unchanged program with breakpoints (`to_jdi`), or as a JUnit test with latches (`to_latches`).
- Expanded [JDWP support](docs/reference/debugging-protocol.md) for IntelliJ and `jdb`: class loaders and modules, objects that refer to an object, array allocation, breakpoints for one object, and monitor ownership. A test runs the same session on a real JVM and in determino (`python/tests/test_jdwp.py`).
- **Fixed:** a debugger's instance count of a class was one too high.
- `publish-pypi.yml` publishes the wheels of a specified release to PyPI.

## 0.116.0, 1 January 2027

- [`scripts/library_programs.py`](docs/software.md) runs small programs of 127 libraries on a real JVM and in determino, and compares what they print. The nightly workflow does it on JDK 21 and 25 and on Semeru 21.
- [Fifteen more libraries](docs/software.md) print what they print on a real JVM, among them ActiveMQ Artemis, Aeron, Helidon, Infinispan, JGroups, Nashorn, and Reactor Netty.
- **Fixed:** a program that polls for datagrams without waiting (`receive` on a non-blocking channel, `selectNow`) receives them in [`world.run()`](docs/reference/emulated/network.md#delivery). It ran forever. A program that waits for its datagrams keeps its step numbers.
- **Fixed:** a class file of version 50 (Java 6) that has branches and no `StackMapTable` runs again; 0.115.0 rejected it with a `VerifyError`.
- On a Semeru JDK, `Class.getMethods` includes the methods that a class inherits from interfaces, and `Class.getDeclaringClass` works for a class declared in a method.
- `Class.getDeclaringClass` throws an `IncompatibleClassChangeError` for a class declared in a method if the enclosing class doesn't list it, as on a real JVM.

## 0.115.0, 1 January 2027

- **Stale loads:** `world.stale_loads()` (`staleLoads()` in Java and JavaScript, `stale-loads` in the debugger) lists [each load that returned an older value](docs/guides/memory-order.md#find-the-loads-that-were-stale) than another thread had already stored, along with the missed store.
- **Bookmarks:** `world.bookmark(name, note, thread)` (also in Java and JavaScript), or `bookmark` in the debugger, names a moment of the recorded run, and `goto-bookmark` returns to it. [Bookmarks are saved with the session](docs/guides/debugger.md#save-and-replay-a-session).
- **Locale and time zone:** On Linux, `LC_ALL`, `LC_CTYPE`, `LC_MESSAGES`, and `LANG` [select the language and character set](docs/reference/emulated/time.md#language-and-character-set). With `LC_ALL=C`, `System.out` prints `?` for non-ASCII characters, as in a container without a locale. `TZ` sets the time zone as a name (`Europe/Paris`) or a rule (`CET-1CEST,M3.5.0,M10.5.0/3`).
- **The real world:** `WatchService` reports changes in this computer's directories made by the program itself or by other processes. On Linux, a directory is examined 20 times a second.
- **Modules:** A program on the class path given modules (`--module-path`, `--add-modules`) can use their classes. `--limit-modules`, `--upgrade-module-path`, and `--patch-module` work for a program's own modules.
- Runs with points at places (`load X.f`, `store X.f`) and access logs run three to six times as fast in long programs.
- `pending_views` accepts `limit` and `include_jdk=False` (`pendingViews` in Java and JavaScript). A large program on ARM can have over 500,000 pending views.
- The message for a busy-waiting thread names the first line of its loop, regardless of where in the loop the run ended.
- **Fixed:** `load` in the debugger works for a session whose program has ended.

Step numbers in saved scripts shift: the class path's `ProtectionDomain` is created before `main`, as on a real JVM, so a program's first `new Thread` takes about 5,900 fewer steps on Java 17 and 21.

Closer to a real JVM:

- `FileInputStream`, `FileOutputStream`, and `RandomAccessFile` throw `IndexOutOfBoundsException` for a part of an array that does not exist.
- Files on a machine's disk from the start have a last-modified time at the start of 2026, when the machine's clock starts. `File.lastModified()` returns 1970 for a missing file.
- `java.io.File` does not use the encoding from `-Dfile.encoding` for file names.
- `-D` does not change properties that a JVM sets itself, such as `java.vm.name`.
- A class loader that refuses a class is asked once for each class whose file names it, also by a method reference, `Class.getPermittedSubclasses`, `getNestMembers`, and `getDeclaredClasses`, and on OpenJ9 by a class constant or a new array. The error thrown after the first has the cause and stack trace of a real JVM.
- `Class.getPermittedSubclasses` and `getNestMembers` omit classes that cannot be loaded, and `getRecordComponents` works for a record without an accessor method. On OpenJ9, `Class.isSealed` loads no classes.
- A method reference to `VarHandle.get` and similar methods works in classes of a second class loader.
- An enum's constants shared by `EnumSet` and `EnumMap` use one array rather than a new array for each.
- `-XX:-RestrictContended` lets a program use `@Contended`, and fields of a subclass are placed behind the padding of a `@Contended` superclass.
- `ObjectStreamClass.getSerialVersionUID` initializes the class.
- A module layer over a package that the class loader has already used is rejected with the message of the chosen JVM, on HotSpot also with several entries on the class path.
- A JDK module reader finds no file by a name such as `java//util/List.class` or `java/./util/List.class`, and reading a resource from a JDK module does not leave a file open.
- With a security manager, the loader reads a module's class in its own right, so its first use by code without permissions succeeds. `System.gc()` works under a `SecurityManager` that grants few permissions.
- A constant for a module or package outside a module's class file is rejected, as is a Java 6 class file with code that is wrong on its only path.
- On JDK 28, `java.lang.foreign`'s linker calls C functions, and AES and `HotSpotDiagnosticMXBean.dumpThreads` work.
- On HotSpot, `-XX:+CrashOnOutOfMemoryError` ends the process with status 134 when the heap is full. `-esa` works with method handles.
- `javax.print` finds no printers.

## 0.114.0, 1 January 2027

- **Options of the `java` command:** `determino-java` and `options=` accept the [JVM options](docs/reference/emulated/jvm.md#options) that start scripts commonly use. `-XX:ActiveProcessorCount`, `-XX:MaxRAMPercentage`, `-XX:+DisableExplicitGC`, and `-XX:+ExitOnOutOfMemoryError` have the same effect as on a real JVM. They accept options that only tune a JVM. They refuse any other option by name.
- `determino-java Hello.java` compiles a source file and runs it, as `java` does. `-version`, `-showversion`, `-help`, `--list-modules`, `--describe-module`, and `--dry-run` also work, including in a JVM that a program starts.
- **Permissions:** `AccessController` checks the protection domains of the methods on the stack, with `doPrivileged`, limited permissions, combiners, and the context that a thread inherits, on JDK 17 and 21 and on Semeru. Classes on the class path have their domain, so a program's own code can be refused.
- **The JDK's tools** such as `jar`, `javac`, `javap` and `keytool` run as processes that a program starts.
- **Assertions:** `-ea` and `-da` accept packages (`-ea:com.example...`), `-esa` and `-dsa` work, and `ClassLoader.setDefaultAssertionStatus` and similar methods have an effect.
- The options `--finalization` and `-XX:-CompactStrings` work.
- A constant such as `static final String NAME = "x"` can be read through reflection's `VarHandle` or `Unsafe` before its class is initialized, as on a real JVM.
- A hidden class is verified when it is defined. OpenJ9 refuses a record or an enum as a hidden class.
- `MethodHandle.invoke` and `VarHandle.get` called by reflection throw the error of the chosen JVM and version.
- `Class.forName` refuses names such as `a//b` with the message of the chosen JVM. A module layer that defines a `java.*` package is refused.
- A class file with a name, descriptor or kind of constant that its version cannot have, or with the same field, method or interface twice, is rejected with the `ClassFormatError` of the chosen JVM and version.
- `ModuleReader.list` works for the JDK's modules.
- On OpenJ9, `System.gc()` waits up to one second for its finalizer thread.
- A view of an address in the padding after an array is empty.
- Copies of a world share what the memory models of ARM, RISC-V and POWER, and the models `views` and `jam`, record for each address. A copy after a long run takes almost no memory. With Scala's library loaded, a copy took 135 MB on ARM and 457 MB on POWER.

## 0.113.0, 1 January 2027

- **Terminals:** `machine.set_terminal(80, 24)` (`setTerminal` in Java and JavaScript) turns the console into a [terminal](docs/reference/emulated/files.md#a-terminal), allowing programs with full-screen interfaces to run. Programs can read individual keys, switch modes with `stty`, and query the terminal size. `machine.screen` holds the lines shown on the terminal. `System.console()` and `Console.readPassword` work when the console is a terminal.
- A Java runtime created by `jlink` with `--compress=2` or `--compress=zip-N` works. Previously, determino reported that the JDK was missing `java.lang.Object`.
- **Files relative to an open directory:** On Linux, `Files.newDirectoryStream` returns a `SecureDirectoryStream`, as on a real JVM. Its entries are resolved through the open directory, even if the directory was renamed or another directory now has its name.
- `UserPrincipalLookupService` looks up users and groups by name (root and the program's user), `ExtendedOpenOption.DIRECT` opens files, and `System.inheritedChannel` returns null. Previously, a program stopped at each of these.
- `/proc/self/fd/` with the file descriptor number of an open directory resolves to that directory.
- **JDK 17:** `System.gc()` and `StackOverflowError` work. Previously, each stopped the program or caused a `NoSuchFieldError`. An `OutOfMemoryError` has a stack trace the first two times, as in HotSpot 17.
- File attributes can be read on early updates of JDK 17, such as 17.0.9. Previously, reading them threw a `NoSuchFieldError`.

## 0.112.0, 1 January 2027

- **JDK 28, early access:** build 28-ea+29 [runs](docs/reference/emulated/jvm.md#jdk-28-early-access), with its object layouts and memory access instructions. With `--enable-preview`, it supports [value classes](docs/reference/emulated/jvm.md#jdk-28-early-access) in interpreted code.
- A class file whose flags contradict each other, such as an abstract final class or a private abstract method, is rejected with the `ClassFormatError` of the chosen JVM. Such a class was defined.
- `-XX:+UseCompactObjectHeaders` works from JDK 24 onwards: an object header takes 8 bytes instead of 12.
- `HotSpotDiagnosticMXBean.getVMOption` returns 0 and 100 for `MinHeapFreeRatio` and `MaxHeapFreeRatio` with the parallel collector, as on a real JVM.
- **JDK 17:** lambda classes have a number, as in `Main$$Lambda$1/0x...`, and `StringCoding.hasNegatives` is an intrinsic. The [differences between JDK 17 and 21](docs/reference/emulated/jvm.md#jdk-17) in HotSpot's barriers and monitors were checked against its sources, and `determino versions` lists them.

## 0.111.0, 31 December 2026

- **Management beans:** a program can read every attribute of the platform's beans on HotSpot and Semeru, for JDK 21 and 25, including committed virtual memory, OpenJ9's collection times and counts, and OpenJ9's processor usage. The compilation bean is present.
- `HotSpotDiagnosticMXBean.dumpThreads` works on JDK 25 for platform and virtual threads, with their monitors, as text and as JSON.
- **Stack traces** include the frames of a real JVM for the class loader in a `ClassNotFoundException` that causes a `NoClassDefFoundError` or comes from `Class.forName`. They also include the frame of a lambda's class in HotSpot thread dumps and in a `StackWalker` with hidden frames. On HotSpot, `OutOfMemoryError` stack traces have at most 32 frames.
- **System properties:** HotSpot provides `sun.management.compiler`. Semeru provides `jdk.extensions.name`, `jdk.extensions.version`, `com.ibm.system.agent.path`, and the AWT properties. On Semeru, `java.vm.info` includes the versions of its parts.
- On Semeru, `Class.getDeclaringClass` and `getCanonicalName` work when another class nested in the same class is missing. `Array.newInstance` with several lengths has its line in a trace.
- `MemoryMXBean.getNonHeapMemoryUsage` has no maximum (-1), as on a real JVM.
- Java tests can play any scripted process: `ScriptedProcess.watcher`, `waitOn` and `woken`, and `World.attach`.

## 0.110.0, 31 December 2026

- **RISC-V:** `memory="riscv"` is a [64-bit RISC-V processor](docs/reference/emulated/memory.md#riscv) with HotSpot's instructions of JDK 21 and 25; `riscv-interpreted` and `riscv-mixed` work as for `arm`. OpenJ9 is not modelled there and stops with an error. The quirk [`riscv-full-fence`](docs/reference/emulated/quirks.md) is off unless switched on.
- The options `--enable-native-access` and, from JDK 24 on, `--illegal-native-access` work as for the `java` command.
- The built-in part of the C library has `posix_madvise` and `getpagesize`, which Lucene calls. A program with Lucene 10 stopped at the first.
- **Fixed:** on a Semeru with a heap limit, such as `-Xmx256m`, references reach their queues, and finalizers and `Cleaner`s run. They never did.
- **Fixed:** `Class.accessFlags` works on JDK 25, and has the right flags for `int` and its like, and `SUPER` on a Semeru.
- **Fixed:** `Package.getPackages` works.
- On a Semeru, a thread that waits to enter a synchronized method has that monitor in `ThreadInfo.getLockedMonitors`, as OpenJ9 lists it.
- The errors for a class that is defined twice, a hidden class within another, and an array beyond the JVM's limit have the words of the chosen JVM.
- **Fixed:** with `memory="arm"`, a thread could stop for good after two loads of one field, if the first got the address from a newer load and the second had taken an older value. The second load now cannot take that value.

## 0.109.0, 31 December 2026

- `machine.limit_disk_bandwidth(bytes_per_second)` (`limitDiskBandwidth` in Java) [limits how fast the drive writes](docs/reference/emulated/files.md#time-on-the-disk): `FileChannel.force` takes longer the more data waits, and a small one waits for a large one before it.
- In Java, `World.cached(name, () -> …)` [keeps a started world in a file](docs/guides/java.md#start-a-slow-program-only-once), so that a slow start runs only once.
- Also in Java: `world.server(port).replay(Recording.read(file, Recording::lines))` [repeats what a real server sent](docs/guides/played-server.md#replay-a-recorded-server), and the class `Recording` records it.
- **IBM Z:** `memory="s390x"` is a [big-endian processor](docs/reference/emulated/memory.md#s390x), for HotSpot and for OpenJ9. Stores wait in a buffer as on x86, but a thread cannot load from a place before its own store to it has reached memory.
- In Java, `client.eachSplit(data, outcome)` and `connection.eachSplit` [divide what a test sends at every byte](docs/guides/played-server.md#split-a-request-at-every-byte), one place per run, and list the places where the program behaves differently. `eachTruncation` closes the connection there instead.
- `world.history_profile()` (`historyProfile` in Java, `profile` in JavaScript) shows [where the steps of a recorded run went](docs/guides/tests.md#profile-slow-tests), after the run.
- **Renamed in Python.** `determino.kept`, `DETERMINO_KEPT` and `keep_back_from` still work:
  | Old name | New name |
  | --- | --- |
  | `determino.kept(make)`, `DETERMINO_KEPT` | `determino.cached(make)`, `DETERMINO_CACHE` |
  | `replayed.turns`, `replayed.turn_asking(words)`, `replayed.keep_back_from` | `exchanges`, `exchange_containing(words)`, `hold_from` |
  | `connection.owes` (in Java `owes()`) | `connection.pending_reply` (in Java `pendingReply()`) |
- **Fixed:** a class with an instruction that finds too little on the operand stack, or names a local variable or a jump target that the method lacks, gets the right `VerifyError` message for HotSpot and for OpenJ9. On OpenJ9 `defineClass` itself throws it for unknown instructions, variables and targets.
- **Fixed:** on a Semeru 25 a virtual thread in `Object.wait` leaves its carrier, as on HotSpot 25. It kept it.

## 0.108.0, 31 December 2026

- With `jvm="openj9"`, a loop over arrays in local variables can use [vector instructions](docs/reference/emulated/openj9.md#vector-loops): four turns' stores to one `int` array come before their stores to the next. **Changed:** choice numbers of methods with such loops may stand for other code.
- **Fixed:** on an OpenJ9 JDK a string constant with a character above `U+00FF` had a wrong `hashCode`, and could compare wrongly, if the program had made no such string before.
- In Java, `world.profile(() -> world.run().go())` shows which methods took the steps of a run, and `process.views("Box.ready")` how each thread sees a field: what its next load may return, and which of its stores are pending.
- Also in Java: `thread.stepIo`, `pendingStores` and `fileSyscall`, and `machine.clock`, `diskLatency` and `flushStores`.
- `machine.virtual_threads` (`virtualThreads` in Java and JavaScript) lists the [virtual threads](docs/reference/emulated/jvm.md#virtual-threads) that have not ended: their state, what they wait for, their carrier, and their calls, also when no carrier runs them.
- In Java, a test can [play a server](docs/guides/java.md#from-python-to-java) that the program connects to: `world.server(6379).onData((connection, data) -> connection.send("+OK\r\n"))`. A copy of the world has the server too, and `server.eachDroppedReply(outcome)` drops each reply in turn, one per run.
- In JavaScript, a copy of the world has the servers of the script too, and calls their handlers: `server.on(copy)`.
- `networkSummary()` in Java and JavaScript shows what became of all data that was sent.
- **Fixed:** a [profile](docs/guides/tests.md#profile-slow-tests) shows a thread that has exited by its name, not by its number.
- **Renamed in Python:**

  | Old name | New name |
  | --- | --- |
  | `thread.partial_io(n)` | `thread.step_io(n)` |
  | `profile.by("method")`, `profile.by("within")` | `profile.by("self")`, `profile.by("total")` |
  | `network_summary().clean` | `network_summary().is_clean` |

## 0.107.0, 31 December 2026

- Programs run faster again with `memory="plain"` and `memory="x86"`, with the same steps: method calls, strings and maps take 20 to 25% less time, and the start of JUnit, which reads and unpacks classes from a jar, 30% less.
- On HotSpot, compiled code treats a [call site's target](docs/reference/emulated/compiler.md#optimizations) as a constant until it is updated, including for `invokedynamic`. **Fixed:** On both HotSpot and OpenJ9, compiled code could keep calling the old target after `MutableCallSite.setTarget`.
- C2 inlines `Constructor.newInstance` too, for a `Constructor` in a `static final` field on which `setAccessible(true)` was called, and method handles of constructors.
- [C1](docs/reference/emulated/compiler.md#the-quick-compiler-c1) inlines methods with a `try`. **Fixed:** in a handler, and after a `catch` that continues, C1's code loads a field again unless it was loaded before the basic block that throws.
- In Java, a test can be [the client of a server](docs/guides/played-server.md#play-the-client-of-a-server): `world.connectClient(7000)` returns a `Client`, whose `request` sends bytes and returns the reply, and whose `eachExchange` tries every sequence of some messages, as in Python.
- `world.timeline()` shows [when each thread ran](docs/guides/tests.md#see-when-each-thread-ran) and when it was runnable, blocked, or waiting, over the whole history: printed, a chart with a line for each thread. In Python, Java, and JavaScript (`timelineText()` for the chart); `timeline` in the debugger.
- In JavaScript, `world.connectClient(port)` makes the script the client of a server under test: `client.request(data)` returns the reply, and `client.eachExchange(messages, { depth })` sends every sequence of some messages from one moment, as in Python.
- In Java, [`world.eachClockShift(Duration.ofHours(-1), outcome)`](docs/guides/java.md) runs a program once for each time it reads the wall clock, with the clock shifted just before, as `each_clock_shift` does in Python. **Changed:** `AlteredHits` has a component `change` more.
- In Java, `thread.detachCall(value)` has a new thread make the call that a thread stands before, so that it can be done late, as `detach_call` in Python.
- In Java, `world.racesReport()` gives the races as text, `world.monitors()` lists the monitors with their owners and who waits for them, and `world.injectDatagram(bytes, sender, receiver)` sends a datagram in any sender's name.

## 0.106.0, 31 December 2026

- Programs run faster with `memory="plain"` and `memory="x86"`: method calls, strings and maps take 35 to 40% less time. They take the same steps.
- In Java, [`world.eachSpuriousWakeup(outcome)`](docs/guides/java.md) ends each wait once for no reason, as `each_spurious_wakeup` does in Python.
- `options=["-XX:-ShowCodeDetailsInExceptionMessages"]` leaves out what was `null` from the message of a `NullPointerException`, with either JVM. `HotSpotDiagnosticMXBean.getVMOption` reports this option and `HeapDumpOnOutOfMemoryError` as they were given.
- C2 now inlines [reflection](docs/reference/emulated/compiler.md#optimizations) through a `Field` or `Method` stored in a `static final` field after `setAccessible(true)`. For example, `X.getInt(o)` becomes a direct field load and can be reordered like one. `Field` now accesses fields through method handles, matching the JDK, instead of `Unsafe`. **Changed:** The first access through a `Field` takes more steps, so step numbers or schedules recorded with 0.105 may not match programs that use one.

## 0.105.0, 31 December 2026

- `world.each_spurious_wakeup(outcome)` runs a program once for each time a thread waits in `Object.wait` or `LockSupport.park`, and [ends that wait for no reason](docs/guides/tests.md#wake-each-waiting-thread-for-no-reason), as Java allows. It finds a wait under an `if` where a loop belongs.
- In compiled code, loads can now move past [calls that do not access Java memory](docs/reference/emulated/compiler.md#optimizations), such as `System.nanoTime()`, `getClass()`, and `Math.sin()`, and be hoisted out of loops containing them. A loop like `while (!done && System.nanoTime() < end)` with a plain `done` field can therefore run until the deadline expires, matching real HotSpot 21 and 25. With `jvm="openj9"`, clock calls still act as load barriers, matching real OpenJ9. **Changed:** Choice numbers for methods containing such calls may refer to different code than before.
- Points name a nested class as Java code does, `Feed.Listener.onItem`, or as the JVM does, `Feed$Listener.onItem`. The second was the only way before.
- `each_delayed_hit` and the other sweeps over the hits of a point say why the point was never reached, such as a misspelt method: in `unreached`, and when printed. Java's `eachDelayedHit` and `eachAlteredHit` do too.
- The guide shows how to [check that your listener is never called by two threads at once](docs/guides/tests.md#check-that-your-listener-is-never-called-by-two-threads-at-once).
- `detect_races` is faster, most of all with `package`: the start of a program with a signed jar takes 19 seconds instead of 29, and 35 instead of 43 without `package`.
- With `memory="arm"`, a thread no longer stops for good at a deferred load of a `long` when smaller loads around it, for example through `Unsafe`, took its halves from different times. No processor does that, and the run ended as if the program hung.
- In JavaScript, [`world.tryRace(race, outcome)`](js/README.md) runs the other orders of the two accesses of a race, a potential race or a lost update, and lists what the program came to in each, as `try_race` does in Python.

## 0.104.0, 31 December 2026

- `machine.compile_quickly` inlines [methods with branches and methods that can throw](docs/reference/emulated/compiler.md#the-quick-compiler-c1) too, as C1 does. They were calls, and a load after a call is always a new one; now `a = x; check(i); b = x` can give the old `x` twice.
- Programs run faster with `memory="arm"`: a start that verifies a signed jar takes 21 seconds instead of 174. A thread that stored to one field again and again made each of its later loads slower.
- In Java, [`world.tryRace(race, outcome)`](docs/guides/java.md) runs the other orders of the two accesses of a race or a lost update, and lists what the program came to in each, as `try_race` does in Python.
- In JavaScript, [`thread.forceReturn(value)` and `thread.repeatCall()`](js/README.md) skip a call or make it twice, as in Python.
- `until` and `hold_at` accept thread names and patterns: [`world.run(until={"pool-*": "Shop.pay"})`](docs/guides/tests.md) stops when a thread with such a name reaches the point, even if it started during the run.
- Copies of a world share what the race detector has recorded, so sweeps and `try_race` on a world that looks for races need much less memory. For a program of 40 million steps, two copies took 1.7 GB more, and now next to nothing.
- `world.races()` lists [final fields](docs/guides/tests.md#list-the-data-races-of-a-run) that another thread read before the object's constructor was over, for example because the constructor registered `this` as a listener. They were left out.

## 0.103.0, 31 December 2026

- `each_delayed_hit(..., detach=True)` delays [only the call](docs/guides/tests.md#delay-each-hit-of-a-point) and lets the thread that makes it go on, so that one message is late and the sender's next ones overtake it. `thread.detach_call()` does it once.
- Java and JavaScript have the options of Python's `detect_races`: [`world.detectRaces(new RaceOptions().includePotential().exclusiveCalls("Ring.poll"))`](docs/guides/java.md) and `world.potentialRaces()` in Java, and `detectRaces(true, [], {includePotential: true, exclusiveCalls: ["Ring.poll"]})` in JavaScript. With a history, `races()` in both keeps the options that were given. Before, it looked for every race.
- `detect_races` needs much less memory. A small program with a signed jar on its class path needed 5.4 GB after 10 million steps, and now takes 2.3 GB for all of its 131 million steps.
- `world.each_altered_hit(point, change, outcome)` runs a program once for each time a thread reaches a point, [with any change that a function makes to the thread there](docs/guides/tests.md#skip-or-repeat-each-call-of-a-method). **Changed:** the results of `each_skipped_call` and `each_repeated_call` are `AlteredHits` of `AlteredHit` as well, no longer `AlteredCalls`.
- In Java, [`world.eachAlteredHit(point, change, outcome)`](docs/guides/java.md) is the same: `t -> t.forceReturn(true)` leaves a call out, `t -> t.repeatCall()` makes it twice, and `t -> t.throwException(name, message)` lets it fail. `world.happensBefore(first, second)` shows what orders two accesses.
- `machine.compile_quickly` gives [two loads of one place the same value](docs/reference/emulated/compiler.md#the-quick-compiler-c1), as C1 does, unless a volatile access, a monitor, a call, or a store of the same field is between them. `a = x; b = y; c = x` can then give the new `y` and the old `x`, and `a = x; while (x == a) {}` never ends. Real HotSpot 21 and 25 were seen to do both.
- In JavaScript, `world.happensBefore(first, second)`, `world.potentialRaces()` and `thread.throwException(name, message)`, as in Python.
- **Changed:** races that a lock hides by chance are *potential races*: `world.potential_races()` and `detect_races(include_potential=True)` in place of `races_through_locks()` and `through_locks=True`.

## 0.102.0, 31 December 2026

- `world.each_clock_shift(seconds, outcome)` runs a program once for each time it reads the wall clock, [with the clock shifted just before](docs/guides/failures.md#shift-the-clock-at-each-read-in-turn), and lists the runs whose outcome differs: a lease that ends early, a duration below zero.
- `world.detect_races(exclusive_calls="org.example.Ring.poll")` also lists [calls that only one thread at a time may make](docs/guides/tests.md#list-calls-that-only-one-thread-at-a-time-may-make), such as `poll` of a queue for one consumer, when two threads make them with nothing to order the calls.
- `each_delayed_hit` says in which runs [the delayed thread held a lock that others waited for](docs/guides/tests.md#delay-each-hit-of-a-point), so that they could not go on during the delay: `DelayedHits.blocking_hits` and `DelayedHit.blocked_threads`.
- On ARM and POWER, `world.try_race` also tries [the reader's side](docs/guides/tests.md#try-the-other-orders-of-a-race): the load returns the value from before the store, though its thread has seen what was stored later. A flag that is read before the data then lets old data through, even if the writer stores both in order.
- `world.try_race` needs much less memory and time for a large program: the runs of the other orders no longer look for races themselves, so `world.races()` is empty in the outcome function.
- Programs can read [`sun.java.command` and `sun.java.launcher`](docs/reference/emulated/jvm.md), and `java.library.path` has the folders of a real JVM, on Linux, macOS and Windows, with HotSpot and OpenJ9. It was empty. A JVM's start takes a few more steps, so runs that older versions saved don't have the same step numbers.
- `HotSpotDiagnosticMXBean` knows about 50 [options](docs/reference/limits.md) instead of 13, such as `HeapDumpOnOutOfMemoryError`, and a program can set those that HotSpot lets it set. With `jvm="openj9"` it knows none, as on a real one.
- On both HotSpot and OpenJ9, compiled code now inlines calls through a [`MethodHandle` stored in a `static final` field](docs/reference/emulated/compiler.md#optimizations). A getter becomes a direct field load that can be reordered or hoisted out of a loop, and the target of `findStatic`, `findVirtual`, or `guardWithTest` is inlined into the caller. Previously, these remained calls that loads could not move past.
- `world.each_skipped_call(method, outcome)` and `world.each_repeated_call(method, outcome)` run a program once for each call of a method, [with that one call left out or made twice](docs/guides/tests.md#skip-or-repeat-each-call-of-a-method): a message that is lost, or arrives twice. `thread.force_return(value)` and `thread.repeat_call()` do it once.

## 0.101.0, 31 December 2026

- `world.connect_client(port)` connects the script to a server under test, [as its client](docs/guides/played-server.md#play-the-client-of-a-server). `client.request(data)` sends a request, runs the world, and returns what came back, while the server's timeouts stand still. `client.on(copy)` tries another request from the same moment.
- `client.each_exchange(messages, depth)` sends a server [every sequence of some messages](docs/guides/played-server.md#try-every-sequence-of-some-messages) from one moment and shows the replies as a tree: what does it allow before a login, or after half of one?
- `tree.extra_replies(reply)` lists the messages of which the server read a part as messages of their own. `world.connect_client` says what the server's machine listens on, or how its program ended, when the connection is refused.
- `world.races_through_locks()` lists [races that a lock hides by chance](docs/guides/tests.md#list-races-that-a-lock-hides-by-chance): the lock guards neither access, but in this run one thread took it after the other. Turn it on with `detect_races(through_locks=True)`. A run of one thread after another now shows races that it hid.
- The [export-schedule example](examples/export-schedule) writes a thread order found in determino for a real JVM: as a JUnit test with latches, or as one Java file that steers the unchanged program with breakpoints.
- `world.try_race` names the step that forces a deferred store out, if the other thread can't see the store missing before it: `not reached: the processor does the store at the latest before ...`. A lock or a new object with final fields in between is a reason why a race does no harm on ARM. On a world with a recorded history it takes about a third less time.
- `world.stop_reason()` also names the threads that are blocked in a call to the system: `accept`, `connect`, `read`, `write`, or `select`. The JVM calls them runnable, so they were left out.

## 0.100.0, 31 December 2026

- `world.happens_before(access, access)` shows [what orders two accesses](docs/guides/tests.md#find-out-what-orders-two-accesses): the chain of locks, volatile accesses, and thread starts between them. It explains why `races` does not list a pair.
- `world.try_race` also tries what only some processors do. On ARM and POWER, the processor [defers the store past the code that follows it](docs/guides/tests.md#try-the-other-orders-of-a-race), which shows objects published before their constructor's stores. On 32 bits, the other thread runs between the two halves of a `long` or `double`.
- `world.races()` lists races on a `long` or `double` on a 32-bit machine, and on array elements accessed by a vector instruction. They were missing.
- `world.try_race` finds a class again that came from a second class loader, such as each class of a jar. It reported "not reached" for some orders. On ARM, the thread whose store is deferred now stops before a lock forces the store out, so the other thread sees more objects that are not yet complete.
- `world.try_race` also takes a race from a run that you directed, with `hold`, `only`, or points to stop at. Set `world.history = True` before the run, and call `try_race` on the world that ran: it [goes back to the access](docs/guides/tests.md#try-the-other-orders-of-a-race).
- `world.access_log` without a recorded history says how to turn it on. A wrong attribute name no longer gets a private name as a suggestion.
- With OpenJ9, an `ArrayIndexOutOfBoundsException` from [compiled code](docs/reference/emulated/openj9.md) has no message, as on a real one. The interpreter's still has.
- `each_delayed_hit` and `each_thrown_exception` accept `show`, to label each run with a value such as the message that was delayed, `on_run`, to print each run as it ends, and `shard`, to [divide a long sweep](docs/guides/tests.md#delay-each-hit-of-a-point) among several processes. `DelayedHits.outliers` lists the runs in which the other threads stayed busy.
- `thread.evaluate` is much faster in a large program: an expression with three method calls took 126 ms in a program with several thousand classes and now takes 7 ms. `when` and `show` no longer take most of the time of a trace or a sweep.
- `SecurityManager.getClassContext` works. SLF4J and other libraries call it to find their caller.
- With OpenJ9, compiled code takes the [monitor of a local object](docs/reference/emulated/openj9.md#monitors-of-local-objects) where a real one does. Two synchronized calls on a local object take it, for example, while a call within a `synchronized` block no longer makes a difference.
- `machine.compile(method, recursion=1)` [inlines a recursive method into itself](docs/reference/emulated/compiler.md#optimizations): once for HotSpot's C2 and twice for OpenJ9. OpenJ9 also turns a tail-recursive method into a [loop](docs/reference/emulated/openj9.md), leaving a single frame in a stack trace.
- Fixed: compiling a native method that no library has, once it was called, crashed. It is refused by name, as before the call.
- Each release has the [JavaScript library](js/README.md) too, as WebAssembly for browsers and Node.js.

## 0.99.0, 31 December 2026

- `world.leaked_threads()` lists [threads that nothing can wake](docs/guides/tests.md#find-threads-that-nothing-can-wake), such as one that waits for a future no other thread can reach. Java and JavaScript have `leakedThreads()`. A run that ends idle names them too.
- `world.each_thrown_exception(point, outcome, exception)` runs a program [once for each time a thread reaches a point](docs/guides/tests.md#throw-an-exception-at-each-hit-of-a-point), and the thread throws an exception there: a pool that refuses one task, a listener that throws once. `thread.throw_exception(exception, message)` throws one in a stopped thread.
- `world.races()` reports [changes made under a read lock](docs/guides/tests.md#list-the-data-races-of-a-run), such as a `get` that updates a counter, in any run where two threads hold the `ReadWriteLock` or `StampedLock` for reading.
- `DelayedHit.other_steps`, for [`world.each_delayed_hit`](docs/guides/tests.md#delay-each-hit-of-a-point), counts the steps that the other threads took while the thread was held, which shows threads that stayed busy.
- The Java library also has [`world.trace` and `world.eachDelayedHit`](docs/guides/java.md#delay-each-hit-of-a-point), and `run().when(condition)`.
- A Java agent can be [attached to a running JVM](docs/reference/emulated/jvm.md#java-agents) on a Semeru JDK. `VirtualMachine.list()` works, and an agent jar that is missing or has no `Agent-Class` prints the JVM's message.
- Fixed: with JDK 17, attaching an agent no longer prints the warning that JDK 21 introduced.
- A program that unpacks a native library and loads it with `System.load` gets an `UnsatisfiedLinkError` if the script doesn't supply that library, so that libraries such as Netty fall back to their Java code. Until now, the run stopped.
- `world.races_report()` names the exceptions that ended a thread, so that an empty report of a program that failed at its start is not taken for a good sign.
- A run that reaches its step limit also names a thread that [waits for the clock while it keeps running](docs/guides/tests.md#find-out-why-a-run-does-not-end). `pace=1` lets time pass with each step.
- On a Semeru JDK, `RuntimeMXBean.getInputArguments()` works.
- Fixed: with an agent on JDK 25, joining strings could stop determino with an internal error.
- `world.machine(0)` is an error that points to `world.machines[0]`. It created a new machine.

## 0.98.0, 31 December 2026

- `world.try_race(race, outcome)` runs a program once for each [other order of the two accesses](docs/guides/tests.md#try-the-other-orders-of-a-race) of a data race or a possible lost update, and shows which orders change the outcome.
- `world.each_delayed_hit(point, outcome)` runs a program [once for each time a thread reaches a point](docs/guides/tests.md#delay-each-hit-of-a-point), holds the thread there until the other threads are idle, and lists the runs with a different outcome.
- `world.trace(point)` lists [each time a thread reaches a point](docs/guides/tests.md#list-every-hit-of-a-point), showing the thread, the line, and a value chosen by the script.
- `world.run(until=point, when=condition)` stops only if the condition returns true for the thread at the point.
- `world.races_report("org.example")` prints the data races and possible lost updates of a package, one line for each field and pair of places. `races` and `lost_updates` also accept `package=`.
- `world.races()` [lists data races](docs/guides/tests.md#list-the-data-races-of-a-run) without counting locks that the JVM takes on its own while loading a class or linking a lambda as an order between two threads.
- `world.detect_races(package="org.example")` also records accesses within the JDK's XML parser and other `com.sun` and `javax` code called by a method of the package, such as a single `DocumentBuilder` shared by two threads.
- The [Find a bug in a library](docs/guides/find-bugs.md) guide maps each question to the call that answers it.
- A run that reaches its step limit names each thread that is [busy-waiting](docs/guides/tests.md#find-out-why-a-run-does-not-end), along with the line of the loop and the values it reads: `poll is busy-waiting at Poller.await:5, reading Poller.ready = false`.
- An IBM Semeru JDK 17 runs with `jvm="openj9"`, using OpenJ9's own `Thread` class.
- **Changed:** with OpenJ9, an interrupt leaves no permit for a later [`LockSupport.park`](docs/reference/emulated/openj9.md#differences-from-hotspot), and `parkUntil` with a time in the past leaves the permit. A program that relies on HotSpot's permit waits, as on a real OpenJ9.
- **Changed:** with OpenJ9, `-Xmn` and `-Xmns` [collect the heap](docs/reference/emulated/openj9.md#differences-from-hotspot) after half as many bytes, because the other half of a real nursery holds objects that survive. `-Xmnx` alone and `-XX:NewSize=` have no effect on OpenJ9. With HotSpot, `-Xmns` and `-Xmnx` are refused.
- With OpenJ9, the message of a `NullPointerException` says what was null in OpenJ9's wording. Stack traces of exceptions created by the JVM include OpenJ9's frames.
- A machine with OpenJ9 includes more of its system properties, such as `com.ibm.vm.bitmode` and `openj9.compiler`.
- Fixed: on a Semeru JDK, a virtual thread could read a `ScopedValue` bound by another virtual thread on the same carrier.
- Fixed: with JDK 17, a refused connection on a `SocketChannel` reports only "Connection refused", as on a real JVM.

## 0.97.0, 31 December 2026

- The Java library also runs a program once for each fault: [`world.eachFailedSyscall`, `world.eachShortIo`, and `machine.eachPowerCut`](docs/guides/java.md#try-every-fault-in-turn) return a `FaultSweep` with the outcomes that differ.
- `world.run(hold_at=point)` [holds each thread that reaches the point](docs/guides/tests.md#hold-each-thread-at-a-point) while the other threads continue. `ended.held` lists these threads. Java uses `holdAt` and `held()`; JavaScript uses `holdAt` and `held`.
- Write the [point](docs/reference/points-and-steps.md#points) for a thread that blocks as `"blocked"` or `"blocked on Queue"`. `"blocks"` and `"blocks Queue"` still work.
- An `Unsafe` access outside its array ends the run with a [`NativeMemoryError`](docs/guides/native-memory.md) that names the array: `out of bounds: access of 4 bytes at offset 32 in int[4]@449496, whose elements are at offsets 16 to 31`.
- `world.detect_races(package="org.example.cache")` [records only accesses](docs/guides/tests.md#list-the-data-races-of-a-run) made by the methods of a package and to its objects.
- The race detector uses less memory: about a third per value, and it drops entries for objects that no thread can reach any more.
- `connection.send` on a closed connection of a [played server](docs/guides/played-server.md) reports `cannot send 4 bytes: connection 0 is closed`.
- **Changed:** in the result of `changes_since` (Java: `changesSince`), the lists of new objects are called `created` and `created_in_all`. Before, they were called `made` and `made_in_all`.

## 0.96.0, 31 December 2026

- `world.each_short_io(outcome)` runs a program once for each read and write that a system could [cut short](docs/guides/failures.md#cut-each-read-and-write-short-in-turn), and lists the runs with a different outcome, such as when a program ignores what `InputStream.read` returns.
- `world.access_log("Till.balance")` lists [every load and store of a field](docs/guides/tests.md#list-every-access-to-a-field) since the start of the run: thread, line, value, and whether a load returned an older value than the last store wrote. It replays the history of a world recorded with `world.history = True`. The method is `accessLog` in Java and JavaScript, and `access-log` in the debugger.

## 0.95.0, 31 December 2026

- Java agents can [wrap native methods](docs/reference/emulated/jvm.md#java-agents) with a prefix, call `getInitiatedClasses`, name jars in `Boot-Class-Path`, and be started by the program's own jar with `Launcher-Agent-Class`.
- Java agents run on a Semeru JDK. With OpenJ9, a class change that is refused prints OpenJ9's warning, and `Class.getMethod` loads only the types that the method it looks for names.
- Machines with OpenJ9 have [OpenJ9's layout](docs/reference/emulated/openj9.md#differences-from-hotspot) of objects and arrays: `Unsafe`'s offsets, object sizes and `@Contended` are those of a Semeru.
- `getDeclaredFields` of a class to which the JVM adds a field, such as `MemberName`, no longer stops the run.
- Where an agent replaces a native method of the JDK by Java code, that code runs. Before, the machine's own version did.
- `world.changes_since(before)`, `changes_shown`, and the debugger's `changes` also list monitors with another owner or entry count, files that were written, synced, created or removed, and sockets with another state or other buffered bytes.
- The point `"stack depth 500"` stops a thread at the first instruction of a method when at least 500 calls are on its stack.
- `socket.each_split(data, outcome)` and `connection.each_split` [divide what a script sends at every byte](docs/guides/played-server.md#split-a-request-at-every-byte), one place per run, and list the places where the program behaves differently.
- **Changed:** a run ends as `idle` when only the JDK's cleaner threads still wait for a time. They check a queue every minute, so before, a program that was stuck ran until the step limit.
- **Changed:** `-Xmn`, `-XX:NewSize=`, and `-XX:MaxNewSize=` had no effect. They now set after how many bytes of new objects the heap is collected, so weak references, cleaners, and finalizers run [at such moments](docs/reference/emulated/jvm.md#references-finalizers-and-garbage-collection) too.
- **Changed:** the point `"lock Queue"` stops a thread before it enters a monitor, whether or not another thread holds it. Before, it stopped only a thread that had to wait; `"blocks Queue"` does that.

## 0.94.0, 31 December 2026

- Programs can call [C functions with `java.lang.foreign`](docs/guides/native-libraries.md#supply-c-functions-for-javalangforeign): `Linker` works, with `malloc`, `strlen`, and other functions of the C library built in. A script supplies all others with `NativeLibrary(jvm, name, functions={...})`. Structs by value, upcall stubs, and `errno` work.
- [Native code can call back into Java](docs/guides/native-libraries.md#call-back-into-java): in a function of a `NativeLibrary`, `yield call.upcall("Listener.changed", listener, 3)` calls a method, a constructor, or an upcall stub, and other threads can run meanwhile.
- With `steps="whole"`, the digests, AES, GHASH, ChaCha20, Poly1305, Base64, and the arithmetic of `BigInteger` and P-256 also take a whole block or number in one step: `machine.intrinsic("all", steps="whole")`. `process.fast_forward()` uses it, so a TLS handshake or a signed JAR that is not under test takes fewer steps. The new name `"bignum"` does the same for the JDK's elliptic curve arithmetic, for which HotSpot has no intrinsic. Intrinsics that are switched off stay off with `"all"`.
- The Java library has native libraries too: `jvm.nativeLibrary("store").method("Store.open", call -> ...)` and `thread.nativeCall()`.
- On Windows, `System.getenv("SystemRoot")` is `C:\Windows` unless the script sets it, and so a program finds C functions there with `Linker.nativeLinker().defaultLookup()`.
- **Changed:** which method OpenJ9's compiler takes a virtual call to have, if only one is possible, follows its own table of classes: a class that was only loaded doesn't count, and an abstract class that overrides the method does.
- `thread.reverse_step_into()` steps back to the last source line that the thread began in any call: from the line after a call, into the method that was called. In Java it is `reverseStepInto()`, in JavaScript `reverseNextLine("into")`, and in the debugger `reverse-step`.
- `process.disassemble(method)` returns a method's instructions as data, each with its source line and the number that the point `Class.method@16` takes.
- Fixed: in a history, a thread that stood at a point while other threads went on was reported there again when it continued, so `replay_continue` stopped where it began and `reverse_continue` stopped twice.
- **Changed:** the debugger's command `rs` is `reverse-step`, as in `gdb`; it was `reverse-stepi`, which is `rsi`.
- A program that spends its time in the JDK's code runs about 30% faster.
- `python3 -m determino.record` puts a recording under its name only when all of it is written.

## 0.93.0, 31 December 2026

- `world.state(path, depth, limit)` sets how many entries of a long list or map come; `limit=None` (JavaScript: `Infinity`) gives all. The default is still 100.
- C2 also finds that an object doesn't leave its method if only another such object refers to it. Its volatile fields and locks then order nothing.
- An error in `process.native_memory_errors` prints as the message of `NativeMemoryError`. Repeated accesses at the same place to the same block are one error with their number in `occurrences`.
- C2 and OpenJ9's compiler can inline a virtual call where several classes have the method: `machine.compile(method, receiver="DirectByteBuffer")`. With `nested=1`, code that uses [a `ByteBuffer`](docs/reference/emulated/compiler.md#buffers-and-memory-segments) accesses its memory with one instruction. A thread that closes an arena waits until such code reaches a poll or a call. **Changed:** compile numbers of methods with such calls.
- The point `"dead local Page"` stops a thread where it has let go of an object that is still in scope and a real JVM could collect it, to [test for a missing `Reference.reachabilityFence`](docs/guides/native-memory.md#free-memory-while-a-method-still-uses-it). Each of `thread.dead_locals` has a `name` and the kind of `safepoint`, or None where no real JVM could collect.
- On ARM, POWER, and with `views`, a load can read a [mapped file](docs/reference/emulated/files.md#mapped-files) as it was before another process stored to it, and see two such stores out of order. Before, every process saw such a store at once. Runs in which no two processes have mapped the same file do not change.
- [A script can supply the methods of a native library](docs/guides/native-libraries.md) (JNI): `determino.NativeLibrary` takes a Python function for each native method, which reads and writes native memory and arrays, and returns a value or throws a Java exception. `thread.native_call` performs a call in parts, with other threads running in between.
- `Class.getFields` works on a Semeru JDK, and `getField` finds inherited fields in OpenJ9's order.
- The [Vector API](docs/reference/emulated/jvm.md#the-vector-api) (`jdk.incubator.vector`) works. `-XX:MaxVectorSize` sets the width of the widest vectors.
- **Changed:** on OpenJ9, a collection ignores local variables that nothing reads again, as its interpreter does.

## 0.92.0, 31 December 2026

- `machine.list_files(directory)` (`listFiles` in Java and JavaScript) returns each file with its inode, links, dirty pages, and [what a power failure would leave of it](docs/reference/emulated/files.md#the-disks-own-steps). `look("disk")` and the debugger's page DISK print the same.
- `world.in_flight()` (`inFlight`) returns what was sent and has not arrived: the bytes and the SYN, ACK, FIN, and RST of each connection, and datagrams, with the time they arrive. `look("links")` and the page NETWORK list connections too.
- `world.sockets()` has the other end of each connection (`peer`), and the accept queue and `backlog` of a listener. Java and JavaScript have `world.sockets()`.
- `process.pending_views()` (`pendingViews`) lists the fields and elements that threads may see differently at this moment, for every memory model. `Views` has the `address`, and `process.read_memory(address, size)` returns the bytes there. `process.architecture` and `process.memory_model` are data, too.
- The page STATE of the debugger's screen describes each field of the world's state.
- `process.directory` and `process.environment` tell a script which working directory and environment variables a program was started with.
- An error about a call that is still in progress no longer prints each byte of a long write.
- **Changed:** many methods have the standard term as their name, in Python, Java, and JavaScript (there as `runAlone`). Python names the new one when a script uses the old.

  | Old name | New name |
  |---|---|
  | `world.rest()`, `world.waits()` | `world.stop_reason()`, `world.thread_states()` |
  | `world.cut(a, b)`, `world.mend(a, b)` | `world.disconnect(a, b)`, `world.reconnect(a, b)` |
  | `world.same_as(other)`, `world.follow(lines)` | `world.state_equals(other)`, `world.replay(lines)` |
  | `machine.type(text)`, `machine.says(text)`, `determino.says(text)` | `machine.send_input(text)`, `machine.outputs(text)`, `determino.outputs(text)` |
  | `machine.put(path, bytes)`, `machine.file(path)` | `machine.write_file(path, bytes)`, `machine.read_file(path)` |
  | `machine.tick(seconds)`, `machine.settle()` | `machine.advance_time(seconds)`, `machine.flush_stores()` |
  | `process.in_order()`, `process.quick()` | `process.sequentially_consistent()`, `process.fast_forward()` |
  | `process.would_clear()` | `process.clearable_references()` |
  | `thread.alone()`, `thread.inside(method)` | `thread.run_alone()`, `thread.on_stack(method)` |
  | `thread.put_off()` | `thread.defer()` |
  | `thread.high_first()`, `thread.element_first(n)` | `thread.access_high_first()`, `thread.access_element_first(n)` |
  | `thread.partly(n)`, `thread.short(n)` (Java: `transferAtMost`) | `thread.partial_io(n)`, `thread.short_io(n)` |
  | `thread.wake()` | `thread.spurious_wakeup()` |
  | `thread.idle_locals`, `IdleLocal`, `thread.forget(local)` | `thread.dead_locals`, `DeadLocal`, `thread.clear_local(local)` |
  | `view.on_its_way` | `view.pending_stores` |
  | the point `"says ready"` | `"outputs ready"`; the old one still works |

## 0.91.0, 31 December 2026

- [Off-heap memory is checked](docs/guides/native-memory.md): a use after free, an access outside a block, a double or invalid free, and an access after unmapping stop the run with `NativeMemoryError` (Java `NativeMemoryException`). The message says which thread did it and where, and where the block was allocated and freed. This covers `Unsafe.allocateMemory`, direct buffers, arenas, and mapped files. **Changed:** these cases raised `NotModelled` before.
- `machine.check_native_memory` lets a run continue and collect the errors, gives freed addresses to later allocations so that a stale address reads another owner's data, and detects reads of uninitialized memory.
- `process.native_blocks` lists the live blocks with their address, size, and place of allocation. The points `"allocates memory"`, `"frees memory"`, and `"uses memory"` stop a thread at them.
- `Unsafe.reallocateMemory` works.
- A run that ends because static initializers wait for each other is reported as a deadlock, with the classes: `"left" initializing A, waiting for initialization of B by "right"`. `world.waits()` gives `initialization of B` and the thread that initializes it. See [a deadlock of static initializers](docs/guides/debugger.md#a-deadlock-of-static-initializers).
- **Changed:** the debugger's commands have the names that `gdb` and IDEs use. The old names still work, except where noted:
  - `step` (`s`) steps into calls, as in `gdb`, and `stepi` (`si`) executes a single step. **`step` did a single step before**, so a saved command file that uses it needs `stepi`. `next` and `step` take a count.
  - `next` was `line`, `finish` was `out`, `continue` was `go`, `suspend` and `resume` were `hold` and `free`, `until-thread` was `begin`.
  - `reverse-next`, `reverse-finish`, `reverse-stepi` and `reverse-continue` were `rline`, `rout`, `rstep` and `rgo`. `reverse-stepi` and `replay-stepi` replace `reverse-step` and `replay-step`, which are gone.
  - `info` was `look`, `visibility` was `views`, `stop-reason` was `why`, `steps` and `execute` were `can` and `do`, `flush` was `settle`.
  - `last-write` was `who`, `allocation-site` was `born`, `trace` was `observe`, `undo` was `back`, `snapshot` was `keep`.
  - `stdin` was `type`, `skew-clock` was `clock`, `power-cycle` was `power`, `disconnect` and `reconnect` were `cut` and `mend`, `flip-bit` was `rot`, `gc` was `collect`, `save-commands` was `record`, `export-test` was `test`.
- HotSpot throws `IllegalMonitorStateException` where a method returns without leaving [a monitor that one of its blocks entered](docs/reference/emulated/jvm.md#threads-and-monitors). OpenJ9 keeps the monitor locked, as the real one does.

## 0.90.0, 31 December 2026

- `world.monitors()`, `process.heap_usage`, `machine.clock` and `machine.disk_latency` in Python, and the same in JavaScript (`heapUsage`, `diskLatency`), return as data what `look` prints as text.
- `world.set_bandwidth(a, b, bytes_per_second)` in Python and `setBandwidth` in Java limit the bandwidth of a link, together with its latency. The debugger has the command `bandwidth`.
- On ARM and POWER, C2-compiled code now emits the store-store barrier after an allocation, so a thread that reads the new object from a plain field [sees the writes from its constructor](docs/reference/emulated/compiler.md#optimizations).
- C2 has [instructions for the plain accesses of `Unsafe`](docs/reference/emulated/compiler.md#plain-accesses-by-unsafe), such as `getInt` and `putLong`. Loads and stores can now move past an access to a field, an array or outside the heap, as in a real one.
- C2 inlines a call of a final method without a check of the object's class. A load of an array element after a locked region no longer takes the value that the thread stored inside it.
- **Changed:** the debugger's help, screen and messages use standard debugger terms. The page KEPT is now SNAPSHOTS.
- **Changed:** `look("locks")` prints `owned by`, `entry count` and `blocked` for monitors.

## 0.89.0, 31 December 2026

- After going back over single steps, doing the same step again keeps the rest of the recorded run, so `replay_continue` and `redo` still work. Any other step starts a different run, and so does a step within a `run`, whose steps are not recorded one by one.
- OpenJ9's compiler has [instructions for the plain accesses of `Unsafe`](docs/reference/emulated/openj9.md#plain-accesses-by-unsafe), such as `getInt` and `putLong`. Loads and stores can now move past them, be joined and be left out as in a real one, depending on whether the place is a field, an array or outside the heap. Plain loads can also move past a plain `VarHandle` load of a static or a volatile field.
- OpenJ9's compiler inlines a call of a final method, or of a method of a final class, without a check of the object's class.
- Going on from a breakpoint no longer stops a second time on the same line when the line begins with a string constant or with the first use of a class.
- `determino.DatagramPeer` in Python simulates a UDP peer, and `world.inject_datagram(data, sender, receiver)` injects a datagram with any sender address. See [Play a UDP peer](docs/guides/played-server.md#play-a-udp-peer).

## 0.88.0, 31 December 2026

- `world.sockets()` in Python lists each socket with its receive buffer, the bytes in its send buffer or in flight, and the threads and selectors that read or write it: see [which side of a connection is stuck](docs/guides/failures.md#find-out-which-side-of-a-connection-is-stuck). `world.rest()` includes connections that still hold data.
- `world.network_summary()` in Python compares data sent with data received while the world was observed: bytes dropped on close or reset, and datagrams that failed, were resent, or went undelivered.
- `thread.fail("EAGAIN")` [fails a send on a non-blocking socket](docs/guides/failures.md#fail-a-send-when-the-send-buffer-is-full) as if the send buffer were full. `possible_errors` and `faults()` include it.
- `world.traffic()` includes writes that a script cuts short with `short`.
- **Changed:** error messages, step descriptions, and the printed state use standard terms, such as `spurious wakeup`, `in flight`, `store buffer`, `not runnable`, and `exited with 0`. Scripts and tests that match these texts can need a change; names of steps and methods are the same.

## 0.87.0, 31 December 2026

- Java can [go back in time](docs/guides/debugger.md#step-backwards-in-time): after `world.recordHistory(true)`, use `undo`, `redo`, `reverseContinue`, and `reverseSteps` of `World`, and `reverseNextLine`, `reverseStep`, and `reverseStepOut` of `EmulatedThread`. New in Java too: `thread.nextLine()`, `stepInto()`, and `stepOut()`.
- After going back, a thread can go forward again through the recorded run, where all other threads do what they did: `thread.replay_next_line()`, `replay_step()`, and `replay_step_out()`, and `replay-continue`, `replay-next`, `replay-step`, and `replay-finish` in the debugger. Any other action starts a different run.
- **Renamed:** `world.on_to(...)` is `world.replay_continue(...)`, and in JavaScript `onTo` is `replayContinue` and `backBy` is `reverseSteps`. Python has `world.reverse_steps(n)` and `world.replay_steps(n)` as well.
- OpenJ9 [reserves a monitor for one thread](docs/reference/emulated/openj9.md#monitors-reserved-for-one-thread), as a real one does: on `x86` the monitors of `StringBuffer` and `Random`, on `power` those of all objects except arrays. The thread then enters and leaves the monitor without a barrier until another thread wants it. `machine.look("locks")` lists the reserved monitors.
- With OpenJ9 on `x86`, compiled code enters a monitor that the thread already holds without waiting for its stores. On `power`, the interpreter has a full barrier there.
- OpenJ9's compiler [joins regions of one monitor](docs/reference/emulated/openj9.md#joined-regions) where a real one does: those of synchronized methods, also across branches and checks. It leaves `synchronized` blocks apart.

## 0.86.0, 31 December 2026

- `thread.evaluate("list.size() > 3")` in Python, Java, and JavaScript returns the value of a [Java expression](docs/guides/debugger.md#evaluate-a-java-expression) in one of a thread's active calls. The methods it calls run in a copy of the world, so the world itself does not change. The debugger's `print` command and an editor's watches, hovers, and breakpoint conditions accept such expressions too.
- A program is notified of collections and of exceeded usage thresholds: listeners on the collectors' beans and on `MemoryMXBean` receive what a real JVM sends, and each collector's `getLastGcInfo` returns its last collection.

## 0.85.0, 31 December 2026

- `machine.set_disk_latency(seconds)` makes each call that [waits for the drive](docs/guides/failures.md#slow-down-the-disk), such as `FileChannel.force`, take that long. `thread.delay(seconds)` delays the single system call that a thread is about to make, such as a read or a name lookup. In Java, use `machine.setDiskLatency` and `thread.delay`; in JavaScript, `thread.delay`; in the debugger, `disk-latency 0.05` and `delay 0.05`; as steps, `disk-latency m/n` and `delay m/p/t/n`.
- The management beans report the [memory pools and collectors](docs/reference/emulated/jvm.md) of a real JVM: `getGarbageCollectorMXBeans` is no longer empty, and `getCollectionCount` counts the collections. Options such as `-XX:+UseZGC`, or `-Xgcpolicy:balanced` with OpenJ9, choose which ones. Usage thresholds can be set and queried.
- On JDK 25, `main` can be an instance method and can have no parameters, as in `void main() { }`. If the main class cannot be loaded or has no `main` to run, the console shows the error message of the `java` command, such as `Error: Could not find or load main class Nope`.
- The option `--enable-preview` enables preview features. Without it, a class compiled with preview features fails with `UnsupportedClassVersionError`; previously, it ran.
- A method with a loop inside a loop can be compiled where the compiler did not end before, for example `Scanner`'s cache of patterns. Every method of `java.util`, `java.lang`, `java.nio`, `java.io`, `java.net`, `java.time`, `java.math`, and `java.text` either compiles or is refused with a reason.
- Methods that create a lambda or a method reference can be compiled. They were refused.
- `Arrays.equals`, `Arrays.mismatch`, and `String.regionMatches` give the right result with HotSpot on the ARM and POWER memories when a load is delayed. In a `chaos` run they could report that equal arrays differ, and serialization could then fail with an `InvalidClassException`.
- `String.hashCode` for Latin-1 text with characters above 127 is right there too, and so are copies between the two encodings of a `String`.

## 0.84.0, 30 December 2026

- `machine.limit_open_files(64)` limits [how many files and sockets](docs/guides/failures.md#limit-the-number-of-open-files) each process of a machine can have open, like `ulimit -n`. A program that does not close what it opens fails as it does on a real system. In Java, use `machine.limitOpenFiles(64)`, in the debugger `open-files 64`.
- A directory stream on Linux and macOS uses two file numbers until it is closed, as on a real JVM. Before, it used none, so a `Files.list` that was never closed went unnoticed.
- Going back to a point, as `world.reverse_continue`, the debugger's `rgo` and an editor's reverse continue do, also finds the places where earlier runs stopped. It went past them.
- In JavaScript, whole numbers above 2^53 in `world.native.state` and `changesSince` are `BigInt`s and no longer rounded.
- `process.references_to(object)` in Python, `process.referencesTo(object, limit)` in Java, and `references WHAT` in the debugger list the fields and array elements that refer to an object.
- A method in which a jump leads to the very next instruction, as `javac` writes for some loops that end in `break`, can be compiled. The emulator stopped with an error there, for example in `ConcurrentSkipListMap.findLast`.
- With HotSpot, `ConcurrentHashMap.initTable` and other methods that read a field both in a loop and behind it can be compiled with every choice. Some choices, the usual one among them, were refused.
- Large methods compile faster: one that took minutes takes about a second.
- On the memories `arm-interpreted`, `armv7-interpreted` and `power-interpreted`, an opaque access is a volatile one with HotSpot too, as in the JDK's Java code that the interpreter runs. A compiled one is still a plain load or store.
- **OpenJ9:** an [IBM Semeru JDK](docs/reference/emulated/openj9.md#its-class-library) works as the machine's JDK, version 21 or 25: `jdk="jdk-21-semeru", jvm="openj9"`. The program then sees OpenJ9's own versions of classes such as `Thread` and `Class`, with their messages, stack traces and management beans.
- **OpenJ9:** with any JDK, more behaviour matches a real one: errors of class files and the verifier, failed call sites, `Class.forName` with unusual names, weak references that only a finalizer's object leads to, stack overflows in the JDK's locks, and the bits of `NaN` results.
- Renamed: `world.back_to` in Python and `world.backTo` in JavaScript are `world.reverse_continue` and `world.reverseContinue`. The debugger command and step `room` is `disk-space`.

## 0.83.0, 30 December 2026

- Links between machines can have a latency: `world.set_latency(a, b, seconds)` in Python, `world.setLatency(a, b, duration)` in Java, `latency 1 0.05` in the debugger, and the step `latency 0/1/50000000` for one direction. What is sent arrives once that time has passed, and `machine.look("links")` shows each link's latency.
- `thread.step_out()` in Python and `out` in the debugger run until the current call has returned. `thread.reverse_step_out()`, `thread.reverseStepOut()` in JavaScript, and `rout` in the debugger go back to where the current call was made.
- **Renamed:** `thread.back_a_line()` is `thread.reverse_next_line()`, and `thread.back_a_step()` is `thread.reverse_step()`. In JavaScript, `backALine()` is `reverseNextLine()`, and `backAStep()` is `reverseStep()`.
- In JavaScript, `machine.referencesTo(object)` returns the addresses that hold a reference to an object, and `machine.viewsAt(address)` returns what each thread sees at an address.
- `js/build.sh` doesn't run `wasm-opt` any more: some versions of it make a module that can't be loaded.

## 0.82.0, 30 December 2026

- In the debugger, `watch changes Till.balance` stops before each write that gives the field a different value.
- In the debugger, `break blocks` stops when a thread blocks, and `catch RuntimeException` also stops before an exception of a subclass is thrown.
- On the `power` memories too, a load takes as long after a hundred thousand stores to its location as after ten.
- In Rust, what Linux, macOS and Windows do differently stands in one table for each system: `crates/guest/src/net/sockets/rules/` for sockets and pipes, `src/os/rules/` for processes, files and names. The code that all three share asks the table and doesn't name a system.

## 0.81.0, 30 December 2026

- The debugger no longer observes each step of a run, so that long runs take less time and memory. It repeats the run when `who`, `born`, `traffic`, `changes`, or a tag first needs to know what a step did. What the commands print is the same.
- In Rust: `History::observed` returns the world as it is now, observed since the history began. Asked again later, it repeats only the steps since then.
- The command line of `determino` has `run [N]`, in which threads take turns, and `cooperative [N]`, in which each thread goes on until it waits. They take the place of `finish`. In Rust, `World::run_cooperative` takes the place of `World::finish` and `World::run_plainly`.
- On the `arm` memories, a load takes as long after a hundred thousand stores to its location as after ten. Programs whose threads compete for one location run several times faster.
- In Rust, the JVM with its compilers is a crate of its own, `determino-jvm`, and so are the requests that a program can make, the network and the quirks, in `determino-guest`. `determino` has them under the same paths as before.

## 0.80.0, 30 December 2026

- The [point](docs/reference/points-and-steps.md#points) `"blocks"` stops a run when a thread blocks and cannot continue on its own. `"blocks Till"` stops only when it waits for a monitor or a lock of that class. In Java, use `Point.blocks()` and `Point.blocks("Till")`.
- **OpenJ9:** its [compiler](docs/reference/emulated/openj9.md#its-compiler) inlines accesses by `VarHandle` and `Unsafe`, and with them the atomic classes. A plain `get` or `set` can move, merge or be left out like the field's own access. Two opaque, acquire or volatile loads of one place can become one.
- **OpenJ9:** on ARM and POWER its [interpreter](docs/reference/emulated/openj9.md#on-arm-and-power-memory) has a barrier of stores after `new` and at the end of every constructor. On the `-interpreted` memories an opaque access is a volatile one. A monitor that a thread waits on is left with a full barrier, in compiled code too.
- `machine.after_power_cuts` and `machine.each_power_cut` accept `representative=True`, which uses [a subset of the disk states](docs/guides/power-cuts.md#cut-the-power-before-each-file-call) instead of raising an error when a program writes too many pages at once to try every combination. In Java, use `machine.afterRepresentativePowerCuts`.
- **JavaScript:** `world.traffic()` lists the bytes that each thread read from and wrote to connections.

## 0.79.0, 30 December 2026

- **OpenJ9:** a machine with `jvm="openj9"` has [OpenJ9's intrinsics](docs/reference/emulated/openj9.md#its-intrinsics) instead of HotSpot's. Its interpreter runs the JDK's Java code, and its compiled code has OpenJ9's own code for the methods that OpenJ9 has code for on that processor. `machine.intrinsics` reports these as `"compiled"`. Startup takes more steps: `machine.intrinsic("all")` turns HotSpot's code on for parts of a run not under test.
- In Rust and JavaScript, `History::for_each_hit` lists every time from now to the end of a history that a thread stands at one of the given points, in one pass. Runs with many points on fields are faster.
- In Rust, `History::replay_with` returns the world with the notes of `observe` or `detect_races`, by repeating the run from where the history begins. A debugger can leave both off until they are needed.
- **JavaScript:** `world.races()` and `world.lostUpdates()`. With a history, they cover the whole run without `detectRaces()` beforehand.
- The history of a long observed run takes less time and memory. Its saved worlds share most of the record of who stored each value.

## 0.78.0, 30 December 2026

- File names on an emulated Windows [match a real Windows Server 2025](docs/reference/emulated/windows.md#files) in more cases: 8.3 short names such as `LONGER~1.HTM`, paths normalized as text before lookup (`missing\..\a.txt`), NTFS's own table for upper and lower case, `::$INDEX_ALLOCATION`, `\\localhost\C$\`, `NUL`, and the paths that `File.getCanonicalPath` rejects. On an emulated macOS, `Path.toRealPath` accepts `a.txt/..`.
- Libraries with their own DNS resolver, such as Netty's, start on an emulated Windows.
- The [point](docs/reference/points-and-steps.md#points) `"changes Till.balance"` stops a run before a store that gives a field a different value. In Java, use `Point.place("Till.balance", "changes")`.
- Python, JavaScript, and Rust read points written as text by the same rules.

## 0.77.0, 30 December 2026

- `world.each_failed_syscall(outcome)` runs the world once for each system call that changes a file, with only [that call failing](docs/guides/failures.md#fail-each-file-call-in-turn), and lists the runs whose outcome differs. With `error="disk_full"`, the disk fills up during the call. This finds programs that ignore how much a write wrote.
- `machine.each_power_cut(directory, outcome)` [cuts the power](docs/guides/power-cuts.md#cut-the-power-before-each-file-call) before each system call that changes a file in a directory, and tries every state that the disk can have kept.
- The point `"changes file /data/"` stops a run before a system call that changes a file. `thread.file_syscall` says what the call does. In Java, use `Point.changesFile("/data/")`.
- **JavaScript:** the [js](js) binding provides determino as WebAssembly for browsers and Node. It supports worlds, runs to points, threads and their calls, fields as each thread sees them, history, saved worlds, and servers that the script plays. It needs no file system: the JDK and the class files are given as bytes. `make js` builds and tests it. It is not published yet.
- In Rust: `java_machine_of` creates a machine from files in memory, and `Image::of_files` creates a JDK. `World::write`, `History::write`, and `History::read` use a stream instead of a path. `Point::read` reads a point as people write it.

## 0.76.0, 30 December 2026

- [`world.lost_updates()`](docs/guides/tests.md#list-the-updates-that-can-be-lost) lists updates that another thread's write can undo, although every access is volatile or under a lock: `count++` on a volatile field, or a value read by one `synchronized` method and written by another. In Java, use `world.lostUpdates()`.

## 0.75.0, 30 December 2026

- Changed many names in the Python and Java libraries and in the debugger to more common ones. The old names are removed:

  | Old name | New name | In Java |
  |---|---|---|
  | `ended.reason` `"at"`, `"rests"` | `"reached"`, `"idle"` | `Reason.REACHED`, `Reason.IDLE` |
  | `world.run(until=p, again=True)`, `thread.until(p, again=True)` | `next_hit=True` | `world.run().until(p).nextHit()` |
  | `world.pass_time(5)` | `world.advance_time(5)` | `advanceTime` |
  | `world.origin(...)`, `world.birth(...)` | `world.last_writer(...)`, `world.allocation_site(...)` | `lastWriter`, `allocationSite` |
  | `thread.touches(p)`, with `Touched` and `Touch` | `thread.accesses(p)`, with `Accesses` and `AccessSummary` | the same |
  | `a.shared(b)`, with `Shared` | `a.conflicts_with(b)`, with `Conflict` | `conflictsWith` |
  | `thread.is_in("Till.pay")` | `thread.inside("Till.pay")` | `inside` |
  | the points `"read socket"`, `"write socket 7000"` | `"reads socket"`, `"writes socket 7000"` | |
  | the debugger's `touches` and `shared` | `accesses` and `conflicts` | |

## 0.74.0, 30 December 2026

- `world.detect_races()` turns on a data race detector. `world.races()` lists the data races from runs since then: pairs of accesses to the same field or array element from two threads, with no happens-before order between them, and at least one a store. Each entry contains the field's name, both threads, and both places in the code. Races inside collections such as `ArrayList` are listed with the line that called them. In Java: `world.detectRaces(true)`, `world.races()`. See [List the data races of a run](docs/guides/tests.md#list-the-data-races-of-a-run).
- `world.run_to(point)` runs like `world.run(until=point)`, but returns the thread that reached the point. It raises `NotReached` if no thread did. The message contains the reason and where each thread stands.
- `server.each_dropped_reply(outcome)` runs the world once for each reply of a [played server](docs/guides/played-server.md#drop-each-reply-in-turn), with only that reply dropped. It lists the runs whose outcome differs, such as a payment made twice because the program did not see the first confirmation.
- `ended.diagnostics` also reports that a thread was held or has ended, which exception is on a program's console, its exit status, and which request a played server has not replied to. `connection.owes` contains the last of these for one connection.
- **Python:** `hold` and `only` take a single thread or name without a list, and `only` takes names and patterns. Passing a single string for `arguments` or `options` is an error, rather than treating it as a list of its letters.

## 0.73.0, 30 December 2026

- `ended.diagnostics` lists reasons why a run reached none of its points, and `print(ended)` includes them. A misspelled point gives `Till has no method pai: did you mean pay?`. A thread that waits for a lock of a held thread gives `bob waits for Till@4711, held by ann, which does not run`. The errors of `thread.until` and the debugger show them too. In Java: `ended.diagnostics()`.
- A run ends at once, with the reason `blocked`, when every thread that is to reach a point is blocked by a monitor that a held thread owns. Timer threads no longer keep such a run going to its step limit.
- `world.run(hold=["pool-*"])` holds every thread whose name matches the pattern, including threads that start during the run, such as the workers of a thread pool. The same goes for `hold("pool-*")` in Java and `hold pool-*` in the debugger.
- On the host's files, network, and clock, a program no longer sleeps forever if the host is so busy that the end of a sleep passes unnoticed.
- The nightly workflow uses JDK 21 for the tests with the newest dependencies, and runs the random programs on the plain, x86-64, and ARM memory models.
- `machine.clock` is now `machine.monotonic_time`.
- More of [HotSpot's intrinsics](docs/reference/emulated/compiler.md#hotspots-intrinsics) are modelled: `Math.exp`, `pow`, and `cbrt`, the conversions between `float` and 16-bit floats, searches in strings with two bytes per character, and comparisons of strings with different numbers of bytes per character.
- `world.state("machines.0.counter")` reports that `/` separates the parts of a path.
- The network layer no longer depends on the operating system layer or on the world. What crosses from machine to machine is in `src/world/network.rs`, and the types that kernel calls use are in `src/guest/calls.rs`.
- `make check` also checks the links in the Rust documentation.

## 0.71.0, 30 December 2026

- The Rust crates, the Python wheels, and the JAR have the metadata that package indexes ask for. The JAR has the coordinates `nz.rd.determino:determino` and the module name `nz.rd.determino`. `java/maven.sh DIRECTORY` puts it into a directory laid out as a Maven repository, with its sources and documentation. [java/example](java/example) is a Maven project that uses it. Nothing is published to a package index.
- The Packages workflow also builds the crates, each from its own contents alone, and tries the Maven repository on Linux, macOS, and Windows.
- A Nightly workflow runs tests that take too long for each change: random programs without data races on each processor's memory model, more orders of the usual test programs, more of the compiler's choices, the newest versions of the dependencies and of Rust, and the packages. `scripts/nightly.py` runs the same parts on your computer.

## 0.69.0, 30 December 2026

- The emulated memory, the emulated disk, and what the other parts share are separate Rust crates: `determino-memory`, `determino-disk`, and `determino-base`. The `determino` crate exports the first two as `determino::memory` and `determino::disk`, with the same paths as before. The memory models do not depend on the JVM, so their tests build and run in about a minute: `cargo test --profile quick -p determino-memory`.
- `make check` also checks which part of the source uses which: `scripts/layers.py` contains the order of the layers and fails if a lower part uses a higher one in a new place.
- **Python:** `machine.clock` is the time on a machine's steady clock, in seconds. A [played server](docs/guides/played-server.md) can use it to expire what it keeps.

## 0.68.0, 30 December 2026

- About 80 more of [HotSpot's intrinsics](docs/reference/emulated/compiler.md#hotspots-intrinsics) are modelled: methods of `Math`, `Integer`, `Long`, `Float`, `Double`, and `Character` that only calculate, and the check of an index. Each takes one step, besides loading its parameters and returning. If a call would throw, the JDK's Java code runs and throws.
- `String.equals` takes one step for each load it makes, 8 bytes at a time, and no others: 12 loads for two strings of 26 characters. Comparisons of strings (`compareTo`, `equals` of strings with two bytes per character) load 8 bytes at a time as well, and `StringUTF16.getChar` and `putChar` make one access of two bytes, as HotSpot's code does.

## 0.67.0, 30 December 2026

- `determino.debug(world)` opens the full-screen view on a world that a script built, or the line debugger when `line=True` or no terminal is present. The debugger starts on a thread of the program and lists a played server as `server (played by the script)`. A run that ends with the program over and only the played server waiting says so, instead of "threads wait".
- In the debugger, `touches POINT` shows what a thread would touch, and `shared THREAD POINT` shows where two threads meet. `help COMMAND` shows help for one command, and `next` is an alias for `line`.
- The Java binding has the same features as the Python binding for runs, points and observation: `Ended` with `stepsByThread()`, `time()` and a readable `toString()` for a run that hits its step limit; `World.where()`; `EmulatedThread.inside`; `World.passTime`; `Run.hold("pool-*")` by name or pattern; `Run.again()`; the points `Point.returns`, `Point.method(name, calledFrom)`, `Point.throwsException`, `Point.readsSocket` and `Point.writesSocket`; `World.traffic()` and `traffic(port)`; and `EmulatedThread.touches` with `Touched.shared`. See [write tests in Java](docs/guides/java.md#from-python-to-java). The played server is in Python only.
- In `world.traffic()` and the debugger's `traffic`, entries for a played server carry its name.

## 0.66.0, 30 December 2026

- A copy of a world shares program memory with the original, page by page, until either one stores to a page. `world.copy()` on a world with 64 MB in use takes 0.7 ms instead of 51 ms, and the moments that the debugger keeps for going back take space only for the pages that differ. Runs are about 4% slower. See [start once, copy often](docs/guides/tests.md#start-once-copy-often).

## 0.65.0, 30 December 2026

- An observed world records what each thread reads from and writes to a TCP connection. `world.traffic()` returns the thread, program line, two addresses and bytes in step order, and `world.traffic(7000)` returns the entries for one port. In the debugger, `traffic` lists them. See [what went over a connection](docs/guides/played-server.md#see-what-went-over-a-connection).
- Points stop a run before a thread reads from or writes to a TCP connection: `"read socket"`, `"write socket 7000"`, `reads_socket()`, `writes_socket(7000)`, and `break write socket 7000` in the debugger.
- `thread.touches(point)` returns what a thread would load, store and lock if it ran alone to a point, without advancing the world. `shared` compares two such results and lists the places where thread order can matter. See [find where two threads meet](docs/guides/tests.md#find-where-two-threads-meet).

## 0.64.0, 30 December 2026

- [`determino.Server`](docs/guides/played-server.md) is a server that the script plays. The program under test connects to it, and Python handlers (`on_connect`, `on_data`, `on_close`) decide what goes back and when. `connection.holding` holds answers back until `connection.release()`, and `server.transcript()` prints what each connection carried.
- `determino.Replayed` plays the server's side of a conversation that `python3 -m determino.record` recorded between a real client and a real server.
- A scripted process can wait for its files with `process.watcher()`, `watcher.watch(file)`, and `process.wait_on(watcher)`. It wakes in a step of its own when a watched file has data to read, before any time passes. `World.attach(process, act)` makes every run call `act` at that moment. If nothing is attached, the run ends there and `Ended.reason` is `"scripted"`.
- A copy of a world gets its own copy of each played server. `determino.debug(world)` opens the line debugger on a world that a script built, and `back` works with a played server attached.
- An `accept` or `read` of a scripted process that would have to wait leaves the world untouched and costs no copy of it.
- In Rust, `World::scripted_waits` and `World::scripted_woken` are the wait, and a run that wakes a scripted process ends as `Ended::Scripted`.

## 0.63.0, 30 December 2026

- Three [points](docs/reference/points-and-steps.md#points): `"returns Till.pay"` stops a thread before a method returns, with the return value as the last item in `thread.calls[0].operands`. `"ArrayList.add from Till.pay"` matches the method only when the second method called it. `"throws IllegalStateException"` matches a `throw` of an exception of that class or a subclass.
- In Python, these are `determino.returns`, `determino.method(name, called_from=...)`, and `determino.throws`. The debugger's `break` and `until` accept them and check the names of their classes and methods.
- The points reference states that an interface method as a point matches that method on everything that implements it, including a proxy.

## 0.62.0, 30 December 2026

- In Python, a run reports details on [how it ended](docs/guides/tests.md#see-how-a-run-ended). `Ended.steps_by_thread` lists the threads that took the run's steps, busiest first, and `Ended.seconds` gives how far the world's time advanced. A run that ends at the step limit prints both, as `<limit after 20000 steps: 99% sweeper; 5970 s of the world's time>`.
- `World.where()` returns one line per thread: its name, whether it can run or what it waits for, and its two innermost calls outside the JDK. `Thread.inside("Till.pay")` reports whether a thread is inside a call of a method.
- `hold=` takes a thread name or a pattern such as `"pool-*"` for the live threads of that name. A name that matches none is an error that lists the names.
- `World.run(until=..., again=True)` lets a thread already at a point pass it, and stops the next time a thread reaches a point.
- `World.pass_time(seconds)` lets that much of the world's time go by: threads run when their waits end within it, and the clocks then advance by the rest.
- In Rust, `World::run_told` and `History::run_told` fill a `Told` with the steps of each thread and the nanoseconds that each machine's clock advanced.

## 0.61.0, 30 December 2026

- An observed run is nearly as fast as an unobserved one: in a measurement of five million steps of a program that computes, it took a fifth longer, compared to two to three times as long previously. Stores and new objects are recorded while a thread runs multiple steps at once.
- The step count (`after N steps` in the debugger) is the same whether a world is observed or not. Previously, a run that executed multiple steps of a thread at once on the way to `main`, or for one thread alone, did not count them.

## 0.60.0, 29 December 2026

- The line debugger starts at the first line of `main`, matching the full-screen view. Running `back` from there goes to the JVM's first step.
- A refused step names its thread as `thread 0/0/1 'one' cannot continue`.

## 0.59.0, 29 December 2026

- [A tour of the debugger](docs/guides/debugger-tour.md) walks through one full-screen session key by key, showing each screen as the debugger prints it: stepping, the pages, what changed and who stored a value, going back, a breakpoint and a watch, a kept moment, a fault, and a deadlock. `scripts/debugger_tour.py` generates the screens from the keys named on the page, and `--check` reports whether the page is up to date.
- In the [full-screen view](docs/guides/debugger.md#full-screen-terminal-view), the bottom line lists the keys for the current page and fits the terminal width. Pressing `?` shows all keys on one page under the groups RUN, STEP BACK, LOOK, BREAKPOINTS, FAULTS, and OTHER. The page names fit in a 100-column terminal.
- MEMORY shows the static fields of the program's classes and the objects reachable from the current thread's locals and the static fields. Pressing `J` includes every value in memory, including the JDK's. The page contains tens of lines instead of tens of thousands, and opens immediately.
- On HEAP, pressing `Enter` on a class lists its objects, showing each object's address, where it was created, and its tag. Pressing `Enter` on an object opens its fields.
- CHANGES and the `changes` command omit values and objects of the JDK's own classes and show their count on one line. Pressing `J` on the screen or running `changes all` lists them. JVM bookkeeping objects are not listed as new objects.
- In SOURCE, `●` in the margin also marks breakpoints set with `:break Till.pay` or `:break Till:15`.
- While a program runs, the status line counts its steps. Pressing `p`, `Esc`, or `Ctrl-C` pauses the run, and the status line reads `paused after N steps`.
- The status line shows a thread's next step only if other threads can see it: a load, a store, a lock. A started thread that has not run reads `not begun yet`, and `n` steps it to its first line.
- `s` steps over a call to a JDK method that has no source file. `C` with no breakpoint returns to the start of `main`. Pressing `Enter` on a kept moment returns to it and closes the list.
- A refused command or step leaves nothing to undo: `back` and `Backspace` still undo the previous move. At the start of a session, they report that there is nothing to go back over.
- `hold network` holds datagrams as well. `World.run(hold=["network"])` leaves a datagram in transit until `step("deliver N")`, just as it leaves a connection's data until `step("arrive ...")`.
- STATE shows the name that an operating system or JVM gives a part in brackets, such as `numbers (fd_table)` and `open (open_files)`.
- A class compiled with line numbers but without a source file name is shown using the file named after its outermost class, if that file exists under `--source`.
- `--keys` accepts search text in the same way as a command: `--keys "5 /Till enter"`.
- `pip` installs the debugger as the `determino` command: `determino -cp classes Main`.
- In the [debugger's protocol](docs/reference/debug-protocol.md), `worldMemory` returns the program's own memory, `worldObjects` returns the objects of a class, `worldObject` returns the fields of one object, and `worldBreakpoints` returns the points set by debugger commands. `worldChanges` accepts `all`. The `worldProgress` event reports how many steps a long run has taken.

## 0.58.0, 29 December 2026

- The debugger lists and injects [faults](docs/guides/debugger.md#inject-faults). `faults` lists every fault available now under NETWORK, CALL, THREAD, PROCESS, and MACHINE, and `faults N` or `faults STEP` injects one. `partition 0,1 2` cuts every link between the specified groups of machines, and `heal` restores every cut link. `back` undoes each of these commands.
- In the [full-screen view](docs/guides/debugger.md#full-screen-terminal-view), `F` opens FAULTS, where `Enter` injects the fault under the cursor and the status line shows what happened. NETWORK shows each link between two machines as open or cut, and each datagram in transit along with whether a cut link is holding it. DISK shows written data that is not safe yet, each with the step that makes it safe.
- The [`rot m/file/byte/bit`](docs/reference/emulated/files.md#a-bit-that-flips-on-the-drive) step flips one bit of a file on the drive without a write. It is exposed as `Machine.flip_bit` in Python, `Machine.flipBit` in Java, and `rot FILE BYTE [BIT]` in the debugger. It works both on a disk without file system rules and on ext4.
- `look` includes `links` (the links between machines and the datagrams on them) and `writes` (what is written to the disk and not safe yet).
- [The debugger's protocol](docs/reference/debug-protocol.md) reference page documents the standard Debug Adapter Protocol requests that the debugger handles, along with each custom request, its arguments, and its result. `worldFaults` returns the list of faults. The debugger handles `attach` and `source`.
- The debugger and the full-screen view [run in two processes](docs/guides/debugger.md#run-the-view-apart-from-the-debugger): `python3 -m determino --serve PORT -cp classes Main` runs the program, and `python3 -m determino --attach PORT` runs the view. Disconnecting the view leaves the program running for the next view to attach.
- In Python, `World.faults()` returns `Fault` tuples containing `part`, `step`, and `description`. In Java, `World.faults()`, `partition`, and `heal` match the Python API.
- `World.faults()` lists `signal` only for machines that support signals; Windows machines have none.

## 0.57.0, 29 December 2026

- The debugger shows [what changed and who changed it](docs/guides/debugger.md#see-what-changed-and-who-changed-it). `changes` lists what the last command changed: memory values, new objects, threads, and console output. `changes NAME` compares the current state with a kept moment. `who EXPRESSION` reports the thread, method, line, and step that last stored a value, and `born EXPRESSION` reports those that created an object. `tag EXPRESSION NAME` assigns an object a name that follows its address wherever it is printed.
- The debugger enables observation from the start so that `who` and `born` can answer. `observe off` or `--no-observe` disables this. An observed run takes the same steps as an unobserved run, and is several times slower during computation.
- In the [full-screen view](docs/guides/debugger.md#full-screen-terminal-view), lines changed by the last move are highlighted: bold on a terminal, or marked with `*` when using `--print`. Pressing `D` opens the list of changes, where `Enter` shows who stored a value or where an object was created.
- The thread that has returned from `main` and is waiting for the other threads is listed as `DestroyJavaVM` in state `RUNNABLE`, matching a JVM. `Thread.ends_jvm` in Python and `EmulatedThread.endsJvm()` in Java report whether a thread is that thread.
- In Python, `World.changes_since` formats each changed value as text according to its kind (`before_shown`, `after_shown`) and each location as `Till.pay:6`. `Process.address_of` returns the address of a field or array element for `World.origin`. In Java, `World.changesSince`, `observe`, `origin`, `birth`, `tag`, and `tags` provide the same functionality, with `addressOf` on a process.
- In the Debug Adapter Protocol, `worldChanges` returns the list of changes, and `worldOrigin` returns who stored a value or created an object. Variables changed by the last move have `changed: true`, and `worldLook`, `worldState`, and `worldThreads` accept `before: true` to inspect the world before the last move.

## 0.56.0, 29 December 2026

- The debugger reports [why a run stops](docs/guides/debugger.md#see-why-a-run-stops): the program has finished, threads are deadlocked, only time remains, or threads are waiting for something nothing will provide. `why` prints this reason along with each waiting thread, what it waits on, and the thread holding it. `World.rest()` and `World.waits()` in Python and Java return the same information as data.
- The [full-screen view](docs/guides/debugger.md#full-screen-terminal-view) includes a status line showing, after each move, the current thread, its method and line, and its next step. THREADS is a table showing each thread's state, what it waits on, and who holds it; pressing `Enter` selects a thread as the current thread. STEPS lists thread steps first, followed by stores, the network, the disk, and time.
- Keys in the full-screen view: `r` runs to the cursor line, `R` goes back to it, `Backspace` undoes the last move, `T` switches to the previous thread, `K` keeps the current moment, and `k` lists kept moments with their step counts.
- [Breakpoints](docs/guides/debugger.md#set-breakpoints): `watch Class.field` stops before each write to a field, and `catch [CLASS]` stops before an exception is thrown. An unknown class, field, method, or command name returns an error listing similar names.
- In the Debug Adapter Protocol, `evaluate` without a frame applies to the thread that stopped or was inspected last, `continue` stops at breakpoints set with the `break` command, and a write data breakpoint also stops on a compare-and-set.

## 0.55.0, 29 December 2026

- The [full-screen view](docs/guides/debugger.md#full-screen-terminal-view) displays the entire machine across pages: SOURCE, THREADS, STEPS, MEMORY, HEAP, COMPILER, OS, DISK, NETWORK, CLASSES, CLOCK, CONSOLE, and STATE (a tree of every field in the world). On STEPS, pressing `Enter` executes the step under the cursor. Pressing `M` switches to the next machine.
- `python3 -m determino -cp classes Main arguments` specifies the program in the same format as `java` and opens the full-screen view in a terminal. `--load FILE` opens a saved session in that view, `--line` selects the line debugger, and `--print --keys "n n 3"` prints the screen as text without a terminal.
- `World::state(path, depth)` in Rust, `World.state` in Python and Java, and the debugger's `state` command return the world's state at a given path, truncated at a depth, with large parts counted rather than printed in full. `look` includes `machines`, `os`, `processors`, `stores`, `heap`, and `compiler`.

## 0.54.0, 29 December 2026

- [Memory](docs/reference/emulated/memory.md) lists HotSpot behaviours that the machine does more simply: the interpreter's barrier for `final` fields on 32-bit ARM, the order of stores within a large copy, and when a monitor is inflated.

## 0.53.0, 29 December 2026

- The [`large-copy-streams`](docs/reference/emulated/quirks.md) quirk models JDK 25 HotSpot with AVX-512, which copies 2.5 MB or more using non-temporal stores that do not wait behind the thread's earlier stores. It is off unless switched on, as the processor here has no AVX-512 to choose.
- C2's model does not combine two loads into one where each would then have to come before the other.

## 0.52.0, 29 December 2026

- On `x86` memory, JDK 21 C2 code can also exit a monitor with a plain store (`later`) when threads met at that monitor earlier and none is near now, because HotSpot may still have it inflated ([memory](docs/reference/emulated/memory.md)).

## 0.51.0, 29 December 2026

- HotSpot's monitors have two behaviours on `x86` memory ([memory](docs/reference/emulated/memory.md)). JDK 21 C2 code exits a monitor that a thread waits on using a plain store, so the thread can continue with its stores still waiting (`later`). JDK 25 enters a monitor that the thread already holds without a locked instruction, so its stores can still be waiting there; JDK 21 waits for them.

## 0.50.0, 29 December 2026

- HotSpot's interpreter has its own barriers ([memory](docs/reference/emulated/memory.md)). There is a full barrier behind a native method called by the program's own interpreted code, including one that the compilers have in place (`Object.getClass`, `Unsafe`'s). On `arm`, `power`, and 32-bit ARM memory, there is a store barrier behind every object or array it creates, and on `power` at every `return` of a `void` method, as on `arm`.
- The [`openj9-store-over-fence`](docs/reference/emulated/quirks.md) quirk models OpenJ9's compiler at its hot level, which omits a store that is overwritten behind a `VarHandle` fence. It is off unless switched on, as the compiler here has no levels.

## 0.49.0, 29 December 2026

- On `arm` memory HotSpot's interpreter has its barrier for stores at every `return` of a `void` method: a store behind the call is not seen before a store in the method ([memory](docs/reference/emulated/memory.md)).
- On `arm` and `power` memory a full barrier stands behind leaving a monitor that a thread waits on, as in HotSpot but for C2's code of JDK 21.
- OpenJ9's compiler is modelled ([OpenJ9](docs/reference/emulated/openj9.md#its-compiler)). A compiled method's stores keep their order. A load is made where its value is first needed and can take the value of an earlier load or store of the same place. Two loads of one volatile field with only plain accesses between them can be one. A call, a monitor, a fence or an access that is not plain stops each of these. `machine.compile` takes the same kinds of choices as with HotSpot.
- On OpenJ9, loops, monitors, new objects and calls taken in follow OpenJ9's compiler: no turn of a loop is made ahead of it, a loop's store is never moved ahead of the loop, and calls are taken in up to 30 deep.

## 0.48.0, 29 December 2026

- On `arm` and `power` memory a thread's later stores can go out while a load is still on its way whose value is only divided, or only stored into an array of bytes. Until now a division of whole numbers waited for both of its numbers, and such a store for its value, so some orders that the processors allow were not found. A division by 0 still throws at once, whatever is divided.

## 0.47.0, 29 December 2026

- A method can be compiled on OpenJ9: its code keeps the program's order, and on a `-mixed` memory its thread then has the instructions of OpenJ9's compiler ([OpenJ9](docs/reference/emulated/openj9.md)). Its optimisations are not modelled.
- C2 keeps the store of a new object's constructor where the object is made. Until now a later store to the same field could replace it, or it could be placed after the object was handed to another thread, which then found the field as it was before the constructor. HotSpot's C2 does neither.

## 0.46.0, 29 December 2026

- OpenJ9 on `arm` and `power` memory has its own instructions for volatile accesses, fences, compare-and-swap and monitors, as its compiler emits them (`arm`, `power`) and as its interpreter has them (`arm-interpreted`, `power-interpreted`) ([OpenJ9](docs/reference/emulated/openj9.md#on-arm-and-power-memory)). Only `armv7` is refused.
- A compile stops by name if its two readings of a method ask different choices, instead of recording choices that the code was not made with.

## 0.45.0, 29 December 2026

- On `x86` memory, a thread that leaves a monitor it still holds afterwards no longer waits for its stores: no JVM has a locked instruction there. A store from the inner region can still be waiting when the thread loads next ([`x86`](docs/reference/emulated/memory.md#x86)).
- OpenJ9 on `x86` memory leaves a monitor that nobody else has asked for with a plain store, as its interpreter and compiled code do. With the step `later`, the thread goes on and the release waits in its buffer behind its earlier stores; no other thread gets the monitor until it has reached memory. So two threads that each store inside a monitor of their own and load after it can both load the old value.
- OpenJ9 on `arm` or `power` memory is refused. Until now it ran there with HotSpot's instructions for volatile accesses, monitors and fences, which are not OpenJ9's.

## 0.44.0, 29 December 2026

- C2's vector instructions are of numbers only: a loop that fills an array of references stores one element after the other, as HotSpot's does.
- The check with programs without data races now runs compiled code. In 0.43.0 its two threads were already in their methods when these were compiled, so they went on interpreted, and the check said nothing about the compiler. Each run now asserts that both threads reach compiled code; the programs also hand plain data over by a volatile flag.

## 0.43.0, 28 December 2026

- [Vector instructions](docs/reference/emulated/compiler.md#vector-instructions): C2's array loops with `vector=1` contain real ones. While a thread is in one, a script picks the element that goes next: `thread.element_first(3)`, Java `elementFirst(3)`, or the step `element`. Loops can also be grouped by eight.
- `System.arraycopy` can copy with vector instructions, 32 bytes at a time: `machine.intrinsic("java.lang.System.arraycopy", steps="vector")`.
- A new check of the compiler: generated two-thread programs without data races print, compiled in several ways on `plain` and `x86` memory, only what some order of their statements prints (`tests/raceless.rs`, `scripts/raceless_programs.py`).

## 0.42.0, 28 December 2026

- [C2](docs/reference/emulated/compiler.md#optimizations) now inlines `VarHandle`, compare-and-set, and atomic-class accesses. Plain `get` and `set` operations can be reordered, merged, and hoisted out of loops like regular field accesses, allowing races in code that uses them to be reproduced.
- C2 can inline methods that make calls or allocate objects: `machine.compile(method, nested=1)`. An object can then be published before its constructor's stores.
- C2's vector loops: with [`vector=1`](docs/guides/compiled-code.md#fill-an-array-in-any-order), another thread can see the elements stored by a loop in any order, also on x86.

## 0.41.0, 28 December 2026

- Programs run on [JDK 17](docs/reference/emulated/jvm.md#jdk-17) for Linux.
- With `determino-java`, listing the network interfaces is fast on a Mac too: the computer's own name is looked up only once.
- [Loader constraints](docs/reference/emulated/jvm.md#class-loaders) (JVMS 5.3.4) are checked: if two class loaders have different classes for a name in a shared method or field, the `LinkageError` is that of a real JVM.
- A lambda or other `invokedynamic` call that could not be linked throws its error again on each later execution, without calling the bootstrap method again. As in HotSpot, only the first error has a cause.

## 0.39.0, 28 December 2026

- Class loaders are collected with their classes once nothing holds them, as on a real JVM. `getUnloadedClassCount` counts them.
- [Find what keeps an object](docs/guides/failures.md#find-what-keeps-a-class-loader), such as a class loader that leaks: `machine.gc_root_path(object)`, `gcRootPath` in Java, and `gcroot` in the debugger.

## 0.38.0, 28 December 2026

- `test FILE` in the debugger writes [a Python or JUnit test](docs/guides/debugger.md#turn-a-session-into-a-test) that repeats the session and asserts the values you printed.
- [Java agents](docs/reference/emulated/jvm.md#java-agents) are told of the JDK's own classes as they load, and can change them.

## 0.37.0, 28 December 2026

- Machines created with `ipv6=True` reach each other [by IPv6](docs/reference/emulated/network.md#ipv6). `machine.ipv6_address` returns such an address, and `world.set_addresses` accepts them.
- [A full disk](docs/reference/emulated/files.md#a-full-disk) on macOS and Windows: a write that does not fit writes nothing, and on Windows `setLength` takes space.
- [Symbolic links on Windows](docs/reference/emulated/windows.md#symbolic-links).
- On Linux with JDK 21, a program can set the times of a symbolic link itself.

## 0.36.0, 28 December 2026

- RMI and remote management (JMX over RMI) work, within one JVM and between machines. `java.util.prefs` works on Linux.
- `world.set_addresses("db", [...])` (Java `setAddresses`) sets [what a host name resolves to](docs/reference/emulated/network.md#names): several addresses, other ones later, or none.
- `machine.set_processors(2)` changes what `availableProcessors()` returns while a program runs, like changing a container's limit.
- The step `damage N`: a datagram arrives [with a wrong checksum](docs/reference/emulated/network.md#damaged-datagrams), so a selector reports it on Linux and `receive` returns null.
- `machine.address` returns a machine's IPv4 address.

## 0.35.0, 28 December 2026

- The VS Code extension has a [World view](docs/guides/vs-code.md#the-world-view): all threads side by side with the memory each one sees, stores that other threads do not see yet, and buttons for what can happen next, such as an older value, a packet, a failed system call, or a power cut. The editor marks the line where each thread stands.
- `back` in the debug console of an editor goes back. Before, the editor went on with the world as it was.

## 0.34.0, 28 December 2026

- [Intrinsics](docs/reference/emulated/compiler.md#hotspots-intrinsics) for comparing arrays (`Arrays.equals`, `mismatch`, and `compare`) and for the Montgomery products in `BigInteger.modPow`. Comparing long arrays and an RSA-sized `modPow` take about 30 times fewer steps.

## 0.33.0, 28 December 2026

- Run a program under [chaos](docs/guides/chaos.md): `world.run(chaos=1)`, `chaos(1)` in Java, `determino-java --chaos 1`, and `chaos 1` in the debugger. Threads take turns in a random order for random lengths, stores and network data arrive late and in pieces, reads and writes transfer only a part, and waits end early or late. All of it is legal, so a correct program still completes. The number is a seed: the same seed on the same world gives the same run.
- `thread.wake()` and the step `wake 0/0/1` end a `park` or `Object.wait` for no reason, as Java allows.

## 0.32.0, 28 December 2026

- A script can make a system call fail with an error it chooses, or transfer fewer bytes than the program asked for ([guide](docs/guides/failures.md#fail-reads-writes-and-other-system-calls)): `thread.fail("ENOSPC")`, `thread.possible_errors`, `thread.short(1)`, and the steps `fail 0/0/1/ENOSPC` and `short 0/0/1/1`. In Java: `fail("ENOSPC")`, `possibleErrors()`, `transferAtMost(1)`. In the debugger: `fail ENOSPC`.

Fixes, from a review of all of the code. Programs on the emulated JVM:

- `Arrays.equals`, `mismatch` and `compare` of `long[]` and `double[]` find a difference after the first element. Before, they took such arrays for equal.
- A lock on an object that a static field holds is no longer removed by the compiler's model.
- `arraycopy` and other whole copies are not torn within an element.
- `Runtime.freeMemory`, soft references and running out of memory follow the heap limit more closely.
- A record's `equals` compares and its `toString` names as a real JVM does it, also for nested records.
- Class files that are too new, damaged, or have another name give `UnsupportedClassVersionError`, `ClassFormatError` and `NoClassDefFoundError` with a real JVM's text, and a class that extends itself gives `ClassCircularityError`.
- Skipping, seeking and writing beyond 2 GB and 8 EB, times of files before 1970, locks to the end of a file, and paths that end in `/.` work as on the real systems.
- `Inflater.setDictionary` throws with the text of the earlier error.

In the real world:

- What is stored in a file that was first mapped for reading reaches the file.
- A child process that reads its input late gets all of it.
- `Files.getOwner`, `Files.isSameFile` and the keys of files go by the real owner, group and device.
- Who sends to a connection that the program has closed is told so.
- `setLastModified` works on files that the program may only write, and does not wait for a pipe.
- `MulticastSocket.setTimeToLive` and `setLoopbackMode` have an effect.
- A file larger than 4 GB cannot be mapped, where it filled the memory before.

Debugging and scripts:

- A breakpoint that a thread waits at is reported once, and other threads can go on past it.
- A log point with an unknown name says so and does not end the session.
- The debugger answers senseless commands with an error instead of ending.
- `determino` returns the program's exit code when a JDWP debugger is attached.
- `clock.tick(seconds)` advances by the time asked for on machines whose counter does not run at 1 GHz.
- The Java library sets fields of type `char`, and cuts one direction of a connection.

## 0.31.0, 28 December 2026

- The source has a new structure, and what it does is the same: `src/drive/`, `src/guest/`, `src/net/sockets/` and others are divided into files by subject, and many functions have clearer names. `src/lib.rs` describes the layers, and CONTRIBUTING.md lists the folders.
- The top level of the repository has fewer folders: `clusters` is now `examples/clusters`, and `guests` is `tests/guests`.
- The debugger sets a field by the address of its object, as in `set @449696.names = null`, and looks up static fields in the process of the current thread. Before, it refused the first, and always used the first process of a machine.
- `DeterminoError` is the base class of `NotReached` and `NotModelled` in Python. In Java, `NotReachedException`, `NotModelledException` and `KernelException` extend `DeterminoException`.
- `determino.class_name(obj)`, `determino.address(obj)` and `determino.fields(obj)` say what an object is and has.
- The Python library has types for its native module (`_determino.pyi`), and `py.typed` tells type checkers to use the library's types.
- `determino` exports `Clearable`, `ENDS`, `Hold` and `IdleLocal`, which its signatures use.
- `java/test.sh JAR NAME...` runs only the tests of these names.
- Moved: `python/examples` to `examples/concurrency`, `python/findings` to `examples/jdk-faults`, `examples/speed.rs` to `benches/speed.rs` (`cargo bench --bench speed`), and the Java sources to `java/src/main/java`.

## 0.30.0, 28 December 2026

- Breaking change: many names in the Python and Java libraries are clearer. The table below lists all of them. The names for a method, a parameter or a class are the only change; what they do is the same.
- The guides have a new structure: what each page is for comes first, then the example, then the details.
- The feature matrix and the header of the findings say things in the same terms as the README.
- Error messages, the help of the commands, and the descriptions of the settings in VS Code are clearer.
- `determino-java --most` is `--max-steps`.

| Python before | Python now | Java before | Java now |
|---|---|---|---|
| `determino.new` | `determino.creates` | | |
| `world.can()` | `world.possible_steps()` | `world.can()` | `world.possibleSteps()` |
| `run(most=)`, `until(most=)`, `begin(most=)`, `begin_all(most=)` | `max_steps=` | `run().most(n)`, `run().most(duration)` | `run().maxSteps(n)`, `run().maxTime(duration)` |
| `ended.why`, `ended.at` | `ended.reason`, `ended.thread` | `ended.why()`, `Ended.Why` | `ended.reason()`, `Ended.Reason` |
| `machine.process(name)` | `machine.scripted_process(name)` | `machine.process(name)` | `machine.scriptedProcess(name)` |
| `machine.program(path)` | `machine.register_program(path)` | `machine.program(path)` | `machine.registerProgram(path)` |
| `machine.has_room(n)` | `machine.limit_disk_space(n)` | `machine.hasRoom(n)` | `machine.limitDiskSpace(n)` |
| `after_power_cuts(most=)` | `after_power_cuts(max_states=)` | | |
| `jvm.static(name)`, `jvm.statics(name)` | `jvm.static_field(name)`, `jvm.static_fields(name)` | `jvm.get(name)` | `jvm.staticField(name)` |
| `jvm.compiles(most=)` | `jvm.compile_variants(max_variants=)` | | |
| `jvm.object(address)` | `jvm.object_at(address)` | `jvm.at(address)` | `jvm.objectAt(address)` |
| `thread.stands` | `thread.next_step` | `thread.stands()` | `thread.nextStep()` |
| `thread.older()` | `thread.load_older()` | `thread.older()` | `thread.loadOlder()` |
| `thread.idle`, `Idle`, `Goes` | `thread.idle_locals`, `IdleLocal`, `Clearable` | `thread.number()` | `thread.id()` |
| `call.names`, `call.object(name)` | `call.raw_locals`, `call.local(name)` | `call.names()` | `call.rawLocals()` |
| `profile.all` | `profile.samples` | | |
| `file.shut_output()` | `file.shutdown_output()` | `Act.shutOutput(file)`, `Act.connects(...)` | `Act.shutdownOutput(file)`, `Act.connect(...)` |
| | | `collects(...)` of the settings | `autoCollect(...)` |

## 0.29.0, 28 December 2026

- Breaking change: the class for a scripted process is `ScriptedProcess` in both Python (formerly `Played`) and Java (formerly `PlayedProcess`). The methods that create a scripted process, `Machine.process` and `Machine.program`, are unchanged.
- Rewrote the guides, the reference pages and the docstrings of the Python library to be easier to read.

## 0.28.0, 28 December 2026

- A run in the real world can be recorded and gone back over: `determino-java --save FILE` keeps it with all that came from outside, and `python3 -m determino --load FILE` goes back into it, without touching anything. [How](docs/guides/java-command.md#save-a-run-to-inspect-afterwards).
- In a script, `world.history = True` does the same for `World.real_java`: a copy of the world goes back while the real one goes on.
- VS Code opens a session that was saved when its program had ended.
- A history of a long run keeps fewer copies of the world, so that it takes less memory.

## 0.27.0, 28 December 2026

- `determino-java` runs a program like `java` does, using the host's files, network, clock, terminal, environment, and processes. Supported on Linux and macOS. See the [guide](docs/guides/java-command.md) and [differences from `java`](docs/reference/emulated/host-passthrough.md).
- With `--isolated` the program is in a world of its own, and each run is the same. `--save`, `--input` and `--file` mean that, too.
- `World.real_java` is the same for a script.
- `-p` and `-cp` can stand together in the real world.

## 0.26.0, 28 December 2026

- A program that is a module can be started: `determino-java -p mods -m app/app.Main`, or `options=["--module=app/app.Main"]` with the module path as the files. So can one that a program starts as a process.
- `determino-java` takes `@file` for words of its command line.
- A file of more than 1 GB on the class path is refused with a message, instead of filling this computer's memory.

## 0.25.0, 28 December 2026

- `determino-java` takes the words of the `java` command and runs the program in a world. It says where the threads stand when none can go on, and `--save` keeps the run to go back over. [How](docs/guides/java-command.md).

## 0.24.0, 28 December 2026

- A new guide: [steer the JUnit tests that you have](docs/guides/junit.md), unchanged, with JUnit running in the world.
- Programs with much unpacking, copying and hashing take some percent less time.

## 0.23.0, 28 December 2026

- The debugger, its screen and VS Code's console have commands for what comes from outside: `hold disk`, `hold network` and `hold time`, `tick`, `clock`, `power`, `room`, `cut` and `mend`, `kill` and `term`, `collect`. [How](docs/guides/debugger.md#control-the-disk-clock-network-power-and-gc).

## 0.22.0, 28 December 2026

- The heap has the limit that a real JVM would take on the machine, a quarter of its memory, and `Runtime.maxMemory()` and the memory beans say so. `-Xmx`, `-XX:MaxHeapSize` and `-XX:MaxDirectMemorySize` set others, and options that make no difference here, such as `-Xms` or `-XX:+UseG1GC`, are taken from any `java` command line. [More](docs/reference/emulated/jvm.md#running-out-of-stack-and-memory).

## 0.21.0, 28 December 2026

- A debugging session can be saved and given to somebody else: the world, where it stands, and all that there is to go back over. `save FILE` in the debugger, `world.save(path)` with `world.history`, and "Save This Debugging Session" in VS Code. [How](docs/guides/debugger.md#save-and-replay-a-session).
- `world.script()` tells what was done as lines of text, steps and runs, and `world.follow(lines)` does it again.
- A thread that is held in VS Code's debug console stays held when the program goes on by a button.

## 0.20.0, 28 December 2026

- `python3 -m determino --screen classes Main`: the debugger on one screen of a terminal, with source, threads, calls, locals, the console, and the fields that threads have differently. Its keys go back, too. [How](docs/guides/debugger.md#full-screen-terminal-view).
- Locals, fields and elements can be changed by hand: `machine.change("Till.balance", 3)`, `call.change("amount", 7)`, `set` in the debugger, and Set Value in VS Code.
- `determino.client.Client` speaks the Debug Adapter Protocol from the editor's side, for scripts and tools of your own.
- `stopOnEntry` stops at the beginning of `main`.

## 0.19.0, 28 December 2026

- VS Code goes back in time: Step Back by a line, and Reverse to the last breakpoint before. With a data breakpoint that is where a field was last written. `"stopAtEnd": true` stays when the program has ended, to go back from there. [How](docs/guides/vs-code.md#step-back-in-time).
- Beside the locals VS Code has each field of the call's object and class as each thread has it.

## 0.18.0, 28 December 2026

- VS Code debugs a program in a world: breakpoints with conditions, counts and messages, data breakpoints, exceptions, steps, and determino's own commands in the debug console. [How](docs/guides/vs-code.md). `python3 -m determino.dap` speaks the Debug Adapter Protocol, which other editors have too.
- `call.values`: a call's locals as what they are, `call.source`: its source file, and `jvm.statics("Class")`. A run can stop at a line of a source file, `Point("source", "com/acme/Till.java", 14)`, and before each throw, `Point("throws")`.

## 0.17.0, 28 December 2026

- Back in time. With `world.history = True` a script can go back: `world.back_to("store Box.ready")` to the last write of a field, `thread.back_a_line()`, `thread.back_a_step()`, `world.undo()`, and on again with `world.on_to(...)` and `world.redo()`. In the debugger these are `rgo`, `rline` and `rstep`. What was run is run again, the same way, up to the wanted place.

## 0.16.0, 28 December 2026

- One field as each thread has it: `jvm.views("Class.field")`, or `views Class.field` in the debugger, says what is in memory, what each thread's next load may give, and which stores are on their way. `drain` and `settle` in the debugger bring them to memory.

## 0.15.0, 28 December 2026

- `determino-jdb classes Main` debugs a program in a world with the JDK's own `jdb`: breakpoints, steps, watched fields, exceptions, and calls of methods. `python3 -m determino --listen 5005 classes Main` waits for IntelliJ, VS Code or whatever else speaks [Java's debugging protocol](docs/reference/debugging-protocol.md). While you look, the whole world stands still, and the same commands give the same run.

## 0.14.0, 28 December 2026

- Java agents. `-javaagent:JAR=OPTIONS` among a JVM's options runs its `premain` before `main`, and a JVM can attach an agent to another of its machine, or to itself. Transformers see each class of the program as it is defined, and `redefineClasses` and `retransformClasses` change classes in one step while calls of them go on in the old version. So Mockito 5 and JaCoCo run as they are. [More](docs/reference/emulated/jvm.md#java-agents).

## 0.13.0, 28 December 2026

- `memory="jam"`: what Java's access modes promise and no more, whatever the processor. A reference that is read plainly gives no order to what it leads to, `final` fields apart, and a compare-and-swap is as strong as its name.
- On `views` what a constructor stored is seen through two references as well as through one: a `String`'s bytes, by whoever has the `String`.

## 0.12.0, 28 December 2026

- A stack has an end, where that of a real JVM's interpreter has it: by the bytes that each call takes, for each JVM, system and processor. `-Xss` and the stack size that a `Thread` is made with count. `stack=` still sets a number of calls.
- A JVM's own start takes less time: it is done in stretches, too.

## 0.11.0, 28 December 2026

- A run does a thread's own steps, its loads and its stores in one loop, and not each on its way through all layers. It is the same run, step for step, in less time.
- `with jvm.quick():` is for the part of a run before what is under test: each load and store happens at once, whatever the processor, and work on whole arrays takes few steps. `jvm.in_order()` does the first alone.
- `determino.kept(make, ...)` keeps the world that a function makes in a file, so that a long start is done once, and makes it anew when what it came from has changed.
- `with world.profile() as p:` sees where a program's steps go: by method, with and without what it calls, by thread and by kind. `print(p)` is a table, `p.save(path)` a file for flame graphs. In the debugger it is `profile`.

## 0.10.1, 27 December 2026

- Two threads that each make a lambda's class at the same time get a class each. They could get one name for both, and one of them a `LinkageError`.
- On `arm-8.0-interpreted` a compare-and-set has a barrier before it as well. One that failed could load before an earlier store of its thread was seen, which a real JVM's can't.
- The README says which JVMs are emulated, how many libraries were tested, and how many bugs were found in how many projects.

## 0.10.0, 27 December 2026

- `world.run(seconds=1)` rests where threads only wait for later than that. A program with a thread that looks round every minute went on until its steps were used up. In Java: `run().most(Duration)`.
- A point at a method of an interface, as in `thread.until("Runnable.run")`, stops in whatever implements it. It was never reached.
- `intrinsic("all", steps="whole")` also has `System.arraycopy` of primitives and what `Inflater` writes done at once: for the start of a program with many libraries. Or each alone, `"java.lang.System.arraycopy"` and `"zlib"`.
- In a Java test, `world.java(Till.class)` runs a class that stands beside the test or within it, with the test's class path. `files` can be a class path of several directories and jars, in Python too. A link to nothing among a program's files is left out; it ended the start.
- `static("Main.count")` finds the field of a program with a class path. It said that there is no such field, unless the class's loader was named.
- `thread.is_in("Main.run")` says whether one of a thread's calls is of this method. The class names of calls and objects no longer have `of loader 1` behind them: `call.loader` has the number.
- A store that was put off is done once a compare-and-set behind it can only fail for it. The loop round that went on until a run's steps were used up.
- If no thread of a name begins, the error names those that there are. `thread(name)` refuses a name that several have; it took the oldest. `step` says if a thread can't go on because its own stores aren't in memory yet.

## 0.9.0, 27 December 2026

A second JVM. With `jvm="openj9"` a machine's JVM is [OpenJ9](docs/reference/emulated/openj9.md), the one in IBM Semeru, under the classes of your JDK 21 or 25 for Linux on 64 bits:

- One thread puts references into their queues and runs the finalizers, and queues give the oldest reference first.
- `wait` ends by a notice, an interrupt or its time, and by nothing else.
- On JDK 25 virtual threads wait on a monitor apart from the platform threads, and `notify` takes the newest of them first. A program that works because HotSpot's queue is fair can stand still.
- Exceptions' messages, thread ids, hash codes, the order of methods by reflection and the system properties are OpenJ9's own.
- One [quirk](docs/reference/emulated/quirks.md), `openj9-remove-null`: `ReferenceQueue.remove()` can give `null` when two threads wait.
- Its compiler isn't modelled, so code can't be compiled by hand.

The code is in a clearer order, with the same steps and the same results for HotSpot. For Rust programs some names have moved: what a process's threads hold and wait for is in `os::monitors`.

## 0.8.1, 27 December 2026

- Programs take far fewer steps: [HotSpot's intrinsics](docs/reference/emulated/compiler.md#hotspots-intrinsics) do what the JDK's Java code did before, for digests, AES, ChaCha20, large numbers, Base64, hash codes, and for making, comparing and searching strings. Each load and store of an array is still a step. `machine.intrinsic(name, on=False)` goes back to the Java code at any step, and `machine.intrinsics` lists them.
- `System.arraycopy` takes two steps for each element, a load and a store. It took a third to count.
- `CRC32`, `CRC32C` and `Adler32` take one step for each byte that they load, so another thread can store in the middle of a sum and the sum have a part of that. `CRC32` and `Adler32` took all bytes in one step. `machine.intrinsic(name, steps="word")` and `"whole"` take more in one step.

## 0.8.0, 27 December 2026

Faster, with the same steps and the same results.

- A copy of a world shares with the first what neither has changed: classes, names, objects' descriptions and the disk's files. Copying the world of a small program takes about a fiftieth of the time. So a script that goes back to a copy, or tries several ways from one, gains the most.
- A step takes about a third less.

## 0.7.3, 27 December 2026

- On `power` and `armv7` a plain run could go on until its limit where a script had kept a store to its own thread and another thread spun for it. The store now comes to that thread after each round, as those that wait on the other processors do.
- `setLength` and `write` with a size or place that no file has throw the `IOException` of a real JVM. `setLength(-1)` ended determino itself. A file of more than 16 GiB stops the run by name.
- Directories whose mode doesn't let a user search them are closed on Linux and macOS: what is below can't be read, made or removed.
- Making a name that is taken says so also where the directory can't be written to, and `deleteIfExists` of one that isn't there gives `false`. Both threw `AccessDeniedException`, `Files.createDirectories` on a directory that was there among them.
- `DatagramSocket.disconnect` on Linux gives a socket back the address that it was bound to. It kept that of the connection.
- No file lock outlasts a power failure.
- A Windows machine with `disk="ext4"` keeps the [streams](docs/reference/emulated/windows.md#streams) of files that were synced. A `force` of one ended determino itself.
- A program that has 1,024 files open gets its `IOException` also if the JVM has yet to load a class for that. It went round for ever.
- On ARM and POWER a thread that writes to a file which it has mapped too sees those bytes there. It could read older ones, and on POWER threads could disagree for good about such a place.
- `Class.getModifiers` of an array is that of its elements' class: an array of a private class was public. `Array.newInstance` refuses `void` and more than 255 dimensions, and `Class.forName` names of arrays that none has.
- Opening the file of a UNIX-domain socket fails, as does `Pipe.open` with one file number left, which it no longer uses up.

## 0.7.2, 27 December 2026

- IPv6, if a machine is made with [`ipv6=True`](docs/reference/emulated/network.md#ipv6): `::1`, sockets that speak both kinds, and each system's own words for what fails. It is off by default.
- `null` passes a cast and an `instanceof` without a look for the class, which may be missing. It threw `NoClassDefFoundError`, on which Jersey stopped.
- The JDK's other files under `lib` are there: `javac --release` works, and the certificates in `cacerts` are trusted by default as on a real JVM. There were none before, in silence. Making an `HttpClient` takes some 20 million steps more for them, and `-Djavax.net.ssl.trustStore=NONE` saves these.
- `NoClassDefFoundError` has the `ClassNotFoundException` as its cause.
- `BufferedImage` and `ImageIO` for PNG, GIF and BMP. [Drawing](docs/reference/limits.md) stops the run by name.
- A lambda's class is of the package, the loader and the module of the class where it stands. `String::length` gave one of `java.base`, and Eclipse's compiler stopped on it.
- `System.arraycopy` says as HotSpot does which element doesn't fit.
- `Unsafe.defineClass`, by which Byte Buddy and Mockito's subclass maker put a class into another's loader.
- On Windows a listener with a small backlog could wait for ever for a connection that had been made.
- `FlightRecorder`, `Recording` and events behave as on a JVM built without the flight recorder: the JDK's own exceptions instead of a stop.
- `Socket.sendUrgentData` and `setOOBInline` on all three systems. Sending stopped the run before.
- A `close` with a linger time [waits](docs/reference/emulated/network.md#closes-that-wait-and-urgent-bytes) as each system does. It returned at once.
- On macOS a port below 1024 is refused at a particular address, as there.
- How many small datagrams fit on macOS, and empty ones on Windows, is as on real ones.
- `ThreadMXBean.setThreadContentionMonitoringEnabled(true)`: `ThreadInfo` tells how long threads were blocked and waited. It stopped the run before.

## 0.7.2-alpha.2, 27 December 2026

- `ProcessBuilder` starts another JVM on the same machine, or a program that the script plays: `machine.program("/usr/bin/pg_dump")` ([guide](docs/guides/started-programs.md)).
- `process.terminate()` sends SIGTERM on Linux and macOS: shutdown hooks run while the other threads go on. `sun.misc.Signal` works.
- `environment={"NAME": "value"}` for `System.getenv`, and the options `-ea` and `-da`.
- `WatchService` on Windows, held step by step against a real Windows Server 2025 ([what it tells](docs/reference/emulated/windows.md#watching-a-directory)).
- On macOS bytes that arrive after `shutdownInput` end the connection with a reset, and a write after a reset says "Broken pipe".
- On Windows a program that another starts is found as on a real one, and `java.exe` puts file names in place of `*.txt`.
- `File.list` gives the names in [the system's order](docs/reference/emulated/files.md#the-order-of-a-directorys-names): on macOS APFS's, on Linux another for each `seed`. They were always sorted.
- `java.vm.name`, `java.vm.vendor`, `java.vm.version` and `java.vm.info` are what the JDK's HotSpot says. They were determino's own.

**Known issue.** On Windows a listener with a backlog of n can hand over fewer than n waiting connections, and with a backlog of 1 none. Java asks for 50 unless a program says otherwise.

## 0.7.2-alpha.1, 27 December 2026

- `begin` and `begin_all` take `most`, as `run` does, for a program whose library takes long to start.
- A process that the script plays: `machine.process("backup")` opens, locks and writes files, connects and listens, one call at a time, as a program beside yours would ([guide](docs/guides/several-processes.md)).
- Several JVMs on one machine: `machine.java("Main")` starts another beside the first, with the same disk, clocks and network, and `process.kill()` ends one as `kill -9` does.
- Management beans tell how long a thread or the process ran, how many bytes a thread allocated, and the highest use of the heap. They said -1 or stopped the run before.
- `ProcessHandle.info()` and `allProcesses()`, and `System.console()`, which is null. They stopped the run before.
- On ext4 a page can be [half written](docs/reference/emulated/files.md#a-page-that-is-half-written) when the power fails: the step `tear`. A page was old or new as a whole before.
- Datagrams to groups: `MulticastSocket` and `DatagramChannel.join` ([network](docs/reference/emulated/network.md#delivery)), and `InetAddress.isReachable`. They stopped the run before.
- A program's classes are verified before their first use, as in HotSpot. So classes load when they do there, a missing one is noticed then (Infinispan relies on it), and a wrong class file throws `VerifyError`.
- A native method of a program's own class throws `UnsatisfiedLinkError`, as on a real JVM for a library that isn't there. It stopped the run before.
- On Linux `os.version` is `6.18.44`, not `6`: Hazelcast wants two numbers.
- On macOS two datagram sockets that both allow it can have one port.
- `UserDefinedFileAttributeView` on all three systems, and copies that take such attributes along. Setting one stopped the run before, or threw a misleading exception on Windows, where they are now [streams](docs/reference/emulated/windows.md#streams) of the file.
- Two new pages: [what works, and what is still to do](docs/features.md), and the [120 libraries and applications that run](docs/software.md).

## 0.7.1, 27 December 2026

What the three alphas below brought. The code is that of 0.7.1-alpha.3.

**Known issues.** [What isn't emulated](docs/reference/limits.md) has them all. Those you may meet first:

- A program can't start another process, and a machine has one JVM.
- No native libraries, no IPv6, no Java Flight Recorder.
- `UserDefinedFileAttributeView` stops the run on Linux and macOS, and throws a misleading exception on Windows. `WatchService` stops it on Windows.
- A full disk, and a read that finds half of a write, are there only on Linux.
- macOS and Windows are held against fewer runs of real machines than Linux is. What [macOS](docs/reference/emulated/macos.md) and [Windows](docs/reference/emulated/windows.md) do otherwise is on their pages, as far as we know it.

## 0.7.1-alpha.3, 27 December 2026

- On Linux a read can find half of what another thread is writing to a file ([in the middle of a write](docs/reference/emulated/files.md#in-the-middle-of-a-write)): `thread.partly(bytes)`, the step `partly`. Each call was one step before.
- On macOS `ß` and `ss` are one name for a file, as on a real Mac, and so are all that Unicode's full case folding brings together. A name's length is counted in UTF-16 units there.
- `SO_SNDBUF` and `SO_RCVBUF` change how much a socket keeps ([network](docs/reference/emulated/network.md#buffers)). They were only remembered before, so a small buffer didn't bring short writes about.
- On macOS `/tmp`, `/var` and `/etc` lead into `/private`, and ports, buffer sizes and paths of sockets have that system's limits.
- `File.getFreeSpace()` is 0 for a file that isn't there, and tells of a full disk.
- `WatchService` on Linux ([files](docs/reference/emulated/files.md#watching-a-directory)). It stopped the run before.

## 0.7.1-alpha.2, 27 December 2026

- On ARM and POWER `Instant.now()` could give a wrong time, by minutes or years. It happened only in runs where a script puts loads off (`later`) or takes steps in random orders: the clock was read before the second was known from which it counts.
- [Quirks](docs/reference/emulated/quirks.md): known faults of JVMs and systems by name, as the JDK's exact release has them, to switch off or on (`quirks=` in Python, `.quirk` in Java, `--quirk` in the debugger).
- On the disk `apfs` what a program added to a file and synced with `FileDescriptor.sync` can be lost with the power, as on a real Mac; only `FileChannel.force` keeps it.
- A disk can be [full](docs/reference/emulated/files.md#a-full-disk) on Linux: the step `room`, `machine.has_room(pages)` in Python. A write then writes only a part, or fails.
- A drive that [refuses a page](docs/reference/emulated/files.md#a-drive-that-refuses-a-page), on ext4: the step `refuse`. As on Linux, `force` throws once and then says that all is well.
- `FileChannel.read` into several buffers at once.
- `ThreadMXBean` tells what each thread waits for and holds (`getThreadInfo`, `dumpAllThreads`), and finds those who wait in a circle (`findDeadlockedThreads`). The count of open files is there, too; processor time and load average are said to be not available, by -1. All of these stopped the run.
- With 32 bits, a file can be mapped into memory. Its address had more bits than there are.
- What C2 makes of `VarHandle`'s fences, of an atomic addition and of a volatile load that nobody uses, with three of its known faults ([the compiler](docs/reference/emulated/compiler.md)).
- The debugger shows a letter that the console doesn't have by its number. It ended in a `UnicodeEncodeError` before, on Windows above all.

## 0.7.1-alpha.1, 27 December 2026

- Machines of 32 bits, x86 and ARM, with a JDK for Linux: `bits=32`, or a JDK for 32-bit x86. A plain `long` goes in two halves there. `armv7` is an ARM processor where a store can reach one thread before another.
- A JDK whose vendor gives more properties than others at its start (BellSoft's Liberica) runs, too. It ended in an `ArrayIndexOutOfBoundsException` before.
- `machine.compile_quickly(method)`: what HotSpot's quick compiler C1 makes of a method. A thread can then find its own old value after a volatile load that shows a newer one ([JDK-8391181](https://bugs.openjdk.org/browse/JDK-8391181)).
- Symbolic links, on Linux and macOS.
- `Linker.nativeLinker()` throws `UnsupportedOperationException` instead of stopping the run.
- The beans tell of a pool for the heap and one for classes, and of six VM options, which Lucene reads.
- On JDK 21 a `notify` can be lost to an interrupt of the same moment, as in HotSpot, if a script asks for it (`overlook`).
- On Linux a listener's close can be done in two steps (`shut`): a client that connects in between can read a plain end before the reset.
- On Windows `parkUntil` with a time that is over leaves the thread's permit, as there.
- On `power` a compare-and-set takes no longer the more the threads have stored before.
- determino itself runs on Windows too. The tests that pass on Linux and macOS pass there.
- In the debugger a backslash is one, so that paths on Windows can be typed.
- For each version's tag, CI makes wheels for Linux, macOS and Windows and one jar for all of them (`.github/workflows/packages.yml`), so that Rust isn't needed.
- A program's files get the same numbers on the emulated disk whatever computer runs it. They went by the order in which that computer lists a directory, which a program sees in `BasicFileAttributes.fileKey()`.

## 0.7.0-alpha.1, 27 December 2026

A new determino, written anew in Rust: an emulated machine that runs real Java programs a step at a time, driven from Python, from Java, or by hand in a debugger. It shares no code with 0.4, which runs your code inside a real JVM and searches through its orders. This one doesn't search yet.
