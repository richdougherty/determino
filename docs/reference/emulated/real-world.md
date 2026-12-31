# The real world

[`determino-java`](../../guides/java-command.md) without `--isolated`, and `World.real_java`, make a program work with the computer it runs on. The JVM, its threads, and its memory are still determino's. System calls are passed on.

## What is real

- **Files**: all files, through all Java APIs, including memory-mapped files. A mapping is a copy that is written back when the program forces it, reads or writes the file, or exits.
- **Network**: TCP and UDP, names, and the computer's interfaces.
- **Clocks**, sleep, and the time zone.
- **Processes** that the program starts, with their pipes, files, environment, and ends. The program's own number is the real one.
- **Terminal**, standard output and standard error, signals, environment variables, the user, and the system name.

## What differs from `java`

- It is slower: some hundred times slower when a program computes.
- `java.home` is `/jdk`. A path below it refers to the real JDK, including for processes that the program starts.
- A file larger than 4 GB cannot be mapped ("Map failed"). Smaller files are read whole, whatever part is mapped.
- If another process changes a mapped file in the meantime, the mapping does not show the change until the file is read.
- File locks are always granted. Other processes are not kept out.
- `Files.isReadable` and similar methods go by the file's mode.
- `ProcessHandle.allProcesses()` is empty. A process's own children are present.
- `WatchService` on Linux examines a watched directory 20 times a second. A file that is created and deleted in between is not reported.
- Sockets that have a path end the run with the name of what was asked for.
- Extended file attributes cannot be written or read: "Operation not supported", as on a file system without them.
- A socket closed with `SO_LINGER` 0 closes in the ordinary way. Urgent bytes arrive with the others.
- `SO_REUSEPORT` makes no difference. Two `MulticastSocket`s cannot share a port.
- Datagrams to a group go out by the system's own choice of interface, whatever `IP_MULTICAST_IF` says.
- A connected `DatagramSocket` is not told that nobody listens at the other end: it waits instead of throwing `PortUnreachableException`.
- What [is not emulated](../limits.md) is not available here either, especially libraries with native code.

## What a script can do

You can hold a thread, stop it at a point, and inspect it, as in any world. `hold=["network"]` holds back what has come from outside. Nothing real can be undone.

If you set `world.history = True` before the run, determino records what comes from outside:

- `world.copy()` is a recording of it up to now, and `world.save()` keeps one. In a recording, nothing touches the real world. You can go back in it, and forward along what was done. Held threads and steps other than those that were done make no difference there.
- After the recording's end, its threads continue until one asks for something outside. A script that changes something within it (a field, a file) ends it there in the same way, except for questions that are still the same.
- Everything the program read is in the recording. What a process it started wrote to the terminal by itself is not.
- Loading takes as long as the run had steps to do, without the waiting.

Without a history, `world.copy()` and `world.save()` are refused.

A world has at most one real machine. Other machines beside it are of the usual kind, and do not see it.
