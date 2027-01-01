# Documentation

**New here?** The [tutorial](tutorial.md) takes ten minutes.

**To get something done**
- [Write a test](guides/tests.md) that keeps a fault from returning
- [Find a bug in a library](guides/find-bugs.md): which call answers which question
- [Export a schedule to a real JVM](guides/export-schedule.md): reproduce a thread order without determino
- [Run a program as `java` does](guides/java-command.md), with the same arguments, on this computer or in its own world
- [Steer your existing JUnit tests](guides/junit.md)
- [See memory out of order](guides/memory-order.md)
- [Cut the power](guides/power-cuts.md)
- [Run several machines](guides/several-machines.md), with a network that fails and clocks that differ
- [Run several processes](guides/several-processes.md) on one machine, kill one, or script one yourself
- [Play a server from the script](guides/played-server.md): answer, delay, or replay what a client's server says
- [Script the programs that yours starts](guides/started-programs.md) with `ProcessBuilder`, or ask a JVM to end
- [Choose a run policy](guides/run-policy.md): thread order, quantum, priorities, and when data arrives, wherever a script doesn't decide
- [Run a program under chaos](guides/chaos.md): legal but unusual thread order, delays, and short reads and writes
- [Trigger failures and garbage collection](guides/failures.md) at a step you choose
- [Check off-heap memory](guides/native-memory.md): use after free, accesses outside a block, double frees, and uninitialized reads
- [Script a native library](guides/native-libraries.md): supply a program's JNI methods and C functions as Python functions
- [Test what the compiler may do](guides/compiled-code.md)
- [Debug interactively](guides/debugger.md)
- [A tour of the debugger](guides/debugger-tour.md): one session on the full screen, key by key, with each screen
- [Debug in VS Code](guides/vs-code.md)
- [Write tests in Java](guides/java.md)

**To look something up**
- [Python API](reference/python.md)
- [World files](reference/world-file.md): a program and its machine as JSON, for the debugger and for scripts
- [Points and steps](reference/points-and-steps.md): terms for where a thread stops and what can happen
- [Java's debugging protocol](reference/debugging-protocol.md): how `jdb` and IDEs connect to a world, and what they find there
- [Reports](reference/reports.md): findings, timeline and profile of a run as JSON, for another view or a script
- [The debugger's protocol](reference/debug-protocol.md): the requests that the full-screen view and editors send, for writing another view
- [What works, and what is still to do](features.md), and the [software that runs](software.md)
- [What is emulated](reference/emulated/README.md), part by part, and [what isn't](reference/limits.md)

**To understand it**
- [How it works, and how far to trust it](explanation/how-it-works.md)
- [What determino has found](findings.md): bugs in Netty, the JDK, Kafka, and other projects
- [Speed-ups that aren't made](explanation/speed-ups.md), and why

A test runs every sample on these pages and compares its output.
