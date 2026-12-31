# Java's debugging protocol

Any tool that speaks JDWP (the Java Debug Wire Protocol) can debug a world, including the JDK's `jdb`, IntelliJ, and VS Code. There are three ways to start:

| | |
|---|---|
| `determino-jdb classes Main` | Starts the JDK's `jdb` on the program. It uses the JDK from `--jdk`, or from `JAVA_HOME` if `--jdk` is not given. |
| `python3 -m determino --listen 5005 classes Main` | The program waits at port 5005 for a debugger. Using 0 selects a free port. |
| `-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005` | The same for the Rust command `determino`, written as for `java`. With `server=n`, it connects to a waiting debugger. |

The port is on this computer and cannot be reached from other computers. The program cannot see it because it is not on the emulated machine. The debugger attaches to the first JVM of the first machine, starting from its main class. Other machines and processes continue running alongside it.

## How it runs

- **While the debugger inspects state, everything stops.** This applies even when a breakpoint stops only its thread. Once the debugger lets anything resume, every thread that is not held continues.
- **The thread order is fixed.** Threads take turns as in `world.run()`. The same program with the same commands produces the same run. To try another thread order, hold a thread with `suspend`.
- **Nothing waits for real time.** `Thread.sleep` ends once no other thread can do anything.
- **Values are those in memory.** With `--memory x86` and others, a store still waiting in its thread's buffer is not in memory yet. Any value the debugger sets is visible to all threads at once.
- **An expression with a method call runs that method.** It runs in the paused thread, and the world state changes afterward as with a real JVM. Other threads stay stopped meanwhile, unless the call needs them, such as for a lock held by one of them. Breakpoints inside the call are not reported. If the call cannot finish at all, an error occurs, and everything returns to its state before the call.

## What is supported

| | |
|---|---|
| Stops | Breakpoints, steps by line and by instruction, fields that are read or changed, exceptions, threads that begin and end, classes that are defined |
| Conditions | A thread, an object, a class, class names to include or exclude, a count |
| Inspect | Threads, groups, frames, locals, fields, arrays, monitors, classes, class loaders, methods, modules, all objects of a class, and all objects that refer to an object |
| Change | Locals, fields, elements; calls of methods and constructors; new arrays and strings |

Not supported: stops at method entry and exit or at monitors, `redefine`, `pop`, stopping or interrupting a thread, returning early, and frames of a virtual thread that no thread carries. The debugger is notified of this and reports it.
