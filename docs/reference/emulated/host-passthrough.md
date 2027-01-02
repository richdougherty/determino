# Host passthrough

In host-passthrough mode, a program uses the host's files, network, clock, processes, and terminal. The JVM, threads, and memory remain determino's, with the emulated kernel sitting between the program and the host. Enable it by running [`determino-java`](../../guides/java-command.md) without `--isolated`, or by calling `World.java(..., os="host-passthrough")`.

## What is passed through to the host environment

- **Files:** All files through all Java APIs, including memory-mapped files. A mapping is a copy written back when the program forces it, reads or writes the file, or exits.
- **Network:** TCP, UDP, name resolution, and the host's network interfaces.
- **Time:** Clocks, sleep, and the time zone.
- **Processes:** Child processes started by the program, including their pipes, files, environment, and exit status. The program's own process ID is the host's.
- **Environment:** Terminal, standard output and error, signals, environment variables, user, and system name.

## Differences from `java`

- Compute-heavy code runs roughly a hundred times slower.
- `java.home` is `/jdk`. Paths under `/jdk` resolve to the host's JDK, including in child processes.
- Files larger than 4 GB cannot be memory-mapped (`Map failed`). Smaller files are read in full regardless of the mapped range.
- Changes made to a mapped file by another process are not visible in the mapping until the file is read.
- File locks always succeed and do not exclude other processes.
- `Files.isReadable` and similar methods check only the file's permission mode.
- `ProcessHandle.allProcesses()` returns an empty stream. A process's own children are still visible.
- On Linux, `WatchService` polls watched directories 20 times per second. A file created and deleted between polls is not reported.
- Sockets that have a path terminate the run and report what was requested.
- Extended file attributes cannot be read or written; attempts fail with `Operation not supported`, as on a file system without them.
- Closing a socket with `SO_LINGER` set to `0` performs a normal close. Urgent data arrives inline with normal bytes.
- `SO_REUSEPORT` has no effect. Two `MulticastSocket` instances cannot share a port.
- Multicast datagrams use the OS's default interface regardless of `IP_MULTICAST_IF`.
- A connected `DatagramSocket` does not detect that no peer is listening on the remote port; it blocks instead of throwing `PortUnreachableException`.
- Features that are [not emulated](../limits.md) are unavailable here as well, in particular libraries that use native code.

## Script control and recording

As in any world, you can hold a thread, stop at a point, and inspect state. Passing `hold=["network"]` holds back input arriving from the host. Changes made to the host cannot be undone.

When `world.history = True` is set before a run, determino records all input from the host:

- `world.copy()` returns a recording up to the current point, and `world.save()` writes one to disk. Recordings do not access the host. You can step backwards through them and replay forward along the recorded execution; held threads and alternative steps have no effect there.
- Past the end of a recording, threads continue running until one requests input from the host. Modifying state inside a recording (such as a field or file) ends it there in the same way, except that host requests that remain unchanged are still answered from it.
- Everything the program read is captured in the recording. Output written directly to the terminal by a child process is not.
- Loading a recording takes as long as replaying its steps, excluding any time spent waiting.

Without history enabled, `world.copy()` and `world.save()` are rejected.

A world can have at most one host-passthrough machine. Other machines in the same world are emulated and cannot see it.
