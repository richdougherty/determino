# Java's debugging protocol

A world can be debugged by whatever speaks JDWP, the Java Debug Wire Protocol: the JDK's `jdb`, IntelliJ, VS Code. There are three ways to begin:

| | |
|---|---|
| `determino-jdb classes Main` | the JDK's `jdb` starts on the program. The JDK is that of `--jdk`, else of `JAVA_HOME` |
| `python3 -m determino --listen 5005 classes Main` | the program waits at this port for a debugger. 0 takes a free one |
| `-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005` | the same for the Rust command `determino`, as for `java`. With `server=n` it connects to a debugger that waits |

The port is on this computer and can't be reached from others. The program doesn't see it: it isn't on the emulated machine. Debugged is the first JVM of the first machine, from its main class on. Other machines and processes go on with it.

## How it runs

- **While the debugger looks, all stands still**, also where a breakpoint stops only its thread. Once it lets anything go, whatever isn't held goes on.
- **The order is fixed**: threads take turns as in `world.run()`. The same program with the same commands gives the same run. To try another order, hold a thread with `suspend`.
- **Nothing waits for real time.** `Thread.sleep` is over once nobody else can do anything.
- **Values are those in memory.** A store that still waits in its thread's buffer isn't there yet, with `--memory x86` and others. What the debugger sets is there for all threads at once.
- **An expression with a method call runs it**, in the thread that stands there, and the world is another one after that, as with a real JVM. The others stand still meanwhile, unless the call needs them, as for a lock that one of them has. Breakpoints within it aren't told. If it can't come to an end at all, there is an error, and everything is as it was before the call.

## What there is

| | |
|---|---|
| Stops | breakpoints, steps by line and by instruction, fields that are read or changed, exceptions, threads that begin and end, classes that are defined |
| Conditions | a thread, an object, a class, names of classes to have or to leave out, a count |
| To see | threads, groups, frames, locals, fields, arrays, monitors, classes, methods, modules, all objects of a class |
| To change | locals, fields, elements; calls of methods and constructors |

Not there: stops at the entry and exit of methods and at monitors, `redefine`, `pop`, to stop or interrupt a thread, to return early, and the frames of a virtual thread that no thread carries. The debugger is told so, and says it.
