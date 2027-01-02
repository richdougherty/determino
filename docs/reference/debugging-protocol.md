# Java's debugging protocol

Any tool that speaks JDWP (the Java Debug Wire Protocol) can debug a world, including the JDK's `jdb`, IntelliJ, and VS Code. There are three ways to start:

| | |
|---|---|
| `determino-jdb classes Main` | Starts the JDK's `jdb` on the program. It uses the JDK from `--jdk`, or from `JAVA_HOME` if `--jdk` is not given. |
| `python3 -m determino --listen 5005 classes Main` | The program waits at port 5005 for a debugger. Using 0 selects a free port. |
| `-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005` | The same for the Rust command `determino`, written as for `java`. With `server=n`, it connects to a waiting debugger. |

The port is on this computer and cannot be reached from other computers. The program cannot see it because it is not on the emulated machine. The debugger attaches to the first JVM of the first machine, starting from its main class. Other machines and processes continue running alongside it.

## Execution under a debugger

- **While the debugger inspects state, everything stops.** This applies even when a breakpoint stops only its thread. Once the debugger lets anything resume, every thread that is not held continues.
- **The thread order is fixed.** Threads take turns as in `world.run()`. The same program with the same commands produces the same run. To try another thread order, hold a thread with `suspend`.
- **Nothing waits for real time.** `Thread.sleep` ends once no other thread can do anything.
- **Values are those in memory.** With `--memory x86` and others, a store still waiting in its thread's buffer is not in memory yet. Any value the debugger sets is visible to all threads at once.
- **An expression with a method call runs that method.** It runs in the paused thread, and the world state changes afterward as with a real JVM. Other threads stay stopped meanwhile, unless the call needs them, such as for a lock held by one of them. Breakpoints inside the call are not reported. If the call cannot finish at all, an error occurs, and everything returns to its state before the call.

## Supported debugger features

| | |
|---|---|
| Stops | Breakpoints, steps by line and by instruction, fields that are read or changed, exceptions, threads that begin and end, classes that are defined, methods that are entered and left (with the returned value), threads that wait for a monitor and get it, `Object.wait` that begins and ends |
| Conditions | A thread, an object, a class, class names to include or exclude, a count |
| Inspect | Threads, groups, frames, locals, fields, arrays, monitors, classes, class loaders, methods, constant pools, modules, all objects of a class, and all objects that refer to an object |
| Change | Locals, fields, elements; calls of methods and constructors; new arrays and strings; the code of a class (`redefine`) |
| Control | Drop frames (`pop`), return early from a method, throw an exception into a thread (`kill`), interrupt a thread |

Some details:

- **Dropped frames** release their monitors, and the thread stands before the call again. Changes to fields and arrays stay.
- **A method that returns early** releases its monitors and returns once the thread goes on.
- **A redefined class** can have other code, but the same methods and fields. Calls that are under way continue in the old code.
- **Input is checked.** Values that do not fit their field or variable, fields from another class, and commands that require a stopped thread while it is running are rejected with the protocol's error code, leaving state unchanged.
- **Debuggers can attach sequentially.** When a debugger disconnects, the program continues running and another debugger can attach to the same port. Connections that do not start with the protocol handshake are closed.
- **A method entry** is also reported when a loop jumps back to the first instruction of the method.

Frames of an unmounted virtual thread are not supported; the debugger is notified and reports this. After a garbage collection, an object ID may refer to a different object.
