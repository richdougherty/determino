# The real world

[`determino-java`](../../guides/java-command.md) without `--isolated`, and `World.real_java`, have a program work with the computer that they run on. The JVM, its threads and its memory are still determino's. The system calls are passed on.

## What is real

- **Files**: all of them, by each of Java's ways, also mapped into memory. A mapping is a copy that is written back when the program forces it, reads or writes the file, or ends.
- **Network**: TCP and UDP, names, the computer's interfaces.
- **Clocks**, sleep and time zone.
- **Processes** that the program starts, with pipes, files and environment, and their ends. The program's own number is the real one.
- **Terminal**, standard output and errors, signals, environment variables, the user and the system's name.

## What differs from `java`

- It is slower: some hundred times where a program calculates.
- `java.home` is `/jdk`. A path below it is that of the real JDK, also for a process that the program starts.
- A mapping of a file that another process changes meanwhile doesn't show the change until the file is read.
- A lock of a file is always given: other processes aren't kept out.
- `Files.isReadable` and the like go by the file's mode.
- `ProcessHandle.allProcesses()` is empty. A process's own children are there.
- Watching a directory and sockets that have a path end the run with the name of what was asked for.
- Extended attributes of files can't be written or read: "Operation not supported", as on a file system without them.
- A socket that is closed with `SO_LINGER` 0 closes in the ordinary way, and urgent bytes come with the others.
- `SO_REUSEPORT` makes no difference.
- What [isn't emulated](../limits.md) isn't here either: libraries with native code, above all.

## What a script can do

A thread can be held, stopped at a point and looked at, as in any world. `hold=["network"]` keeps back what has come from outside. Nothing real can be undone.

With `world.history = True` before it runs, what comes from outside is written down:

- `world.copy()` is a recording of it up to now, and `world.save()` keeps one. In a recording nothing touches the real world. One can go back in it, and on along what was done; held threads and other steps than those that were done make no difference there.
- After the recording's end its threads go on until one asks for something outside. A script that changes something within it (a field, a file) ends it there in the same way, but for questions that are still the same.
- Everything that the program read is in it. What a process that it started wrote to the terminal by itself isn't.
- It takes as long to load as the run had steps to do, without the waiting.

Without a history, `world.copy()` and `world.save()` are refused.

There is one real machine in a world at most. Others beside it are of the usual kind, and don't see it.
