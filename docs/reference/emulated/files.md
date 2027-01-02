# Files and disks

Each machine has a disk of inodes and an operating system that behaves like Linux. The JDK's own file classes run unmodified on it, down to their native methods.

## The file system

- Inodes: a file lives as long as it has a name or is open.
- Directories, hard links, rename, permission bits (only the owner's are checked; on Linux and macOS, directory search permission bits are also checked), and times of last change. A file larger than 16 GiB stops the run by name.
- Each file has an owner and group exposed through `Files.getOwner` and the `posix` and `unix` attribute views. They survive a power failure as the permission bits do. Programs run as `user` with UID 1000 (UID 501, group `staff` on macOS), or the UID specified by the `user` setting (`0` is root). New files and directories lack the permission bits in the process's `umask`; the default is `022` unless a [scripted process](../python.md#scriptedprocess) changes it, and child processes inherit that mask. The kernel enforces owner, group, and other permission bits; only the owner or root can change permissions or timestamps. Root can read and write every file. On macOS, new files inherit their parent directory's group.
- `/`, `/etc`, `/usr`, and the JDK files belong to root. The program's files live in `/app`, owned by the program's user. Programs start in `/app` (`C:\app` on Windows), so a relative path like `data/log` resolves to `/app/data/log`; use `working_directory` to override this. The home directory is `/home/user`. Files that a script places in `/tmp` or in a new directory under `/` belong to the program's user.
- `chown` follows Linux rules: root can change ownership to any user or group, while an unprivileged user can only specify themselves and their own group. Set-user-ID bits are not preserved.
- Anonymous files (`memfd_create`) for scripted processes on Linux. They use space on the emulated disk instead of memory.
- Extended attributes (`UserDefinedFileAttributeView`) on Linux and macOS; on Windows, see [streams](windows.md#streams). Scripted processes access them by path using kernel names (for example, `user.note` for Java's `note`). As on Linux, other prefixes are rejected, and `trusted.` and `security.` are restricted to root. They survive a power failure as the permission bits do. Capacity is about 4,000 bytes per file on ext4 and 16,000 bytes per attribute on btrfs.
- The JDK's classes are read-only under `/jdk`. The program's files are under `/app`.

## The operating system

- A process has file numbers pointing to the machine's open files, each with a position. The lowest free number is assigned, at most 1,024 unless the script sets [another limit](#a-limit-on-open-files). Flags and error names are Linux's.
- Console input can be read: `machine.send_input("text")` (the step `type 0 TEXT`) types a line, and a read waits for it. `machine.console` holds what was written. It is a [terminal](#a-terminal) if the script says so.
- Random bytes come from the machine and are identical across runs unless a seed selects a different sequence ([jvm.md](jvm.md#behaviour-that-java-does-not-specify)).

## A terminal

By default, a program's standard input and output are pipes, as if started by a build tool. On Linux, `machine.set_terminal(80, 24)` (`setTerminal` in Java and JavaScript) makes them a terminal of 80 columns and 24 rows. A second call resizes the terminal and sends SIGWINCH to the program.

- `System.console()` is available, `Console.readPassword` hides typed input, and `/dev/tty` can be opened.
- `machine.send_input("text")` sends keystrokes. In canonical mode, typed text is echoed to `machine.console` and the program receives whole lines. Once the program switches the terminal to raw mode, it receives each keystroke immediately. Backspace, Ctrl+U, Ctrl+W, and Ctrl+D edit a line, and Ctrl+C sends SIGINT.
- Java programs can run `stty` and `tty` directly or via `sh -c` to switch modes and query the terminal size without a scripted program. `stty` supports its usual operands: modes such as `-icanon` and `-echo`, `raw`, `cbreak`, `sane`, `min`, `time`, `-g`, `-a`, `size`, and `-F DEVICE`. Any other shell command requires a [scripted program](../../guides/started-programs.md).
- The C library functions that JLine calls on JDK 22 and later work: `isatty`, `ttyname_r`, `tcgetattr`, `tcsetattr`, and `ioctl` for querying the terminal size.
- Escape sequences are written to `machine.console` unmodified. `machine.screen` (`screen()` in Java) holds the lines displayed on the terminal, and `machine.cursor` (`cursor()`) holds the cursor position. When a program queries the terminal (for example, for the cursor position), it receives an xterm response as typed input.

```java
public class Confirm {
    public static void main(String[] args) throws Exception {
        new ProcessBuilder("stty", "raw", "-echo").inheritIO().start().waitFor();
        System.out.print("\033[2J\033[HSave? (y/n)");
        System.out.print("\033[3;5H" + (System.in.read() == 'y' ? "Saved" : "Not saved"));
        System.out.flush();
    }
}
```

```python
import determino

world = determino.World()
machine = world.java("classes", "Confirm")
machine.set_terminal(40, 5)
world.run(hold="time")
print(machine.screen[0], machine.cursor)
machine.send_input("y")
world.run()
print(machine.screen)
```

```text
Save? (y/n) (0, 11)
['Save? (y/n)', '', '    Saved', '', '']
```

The test programs `Terminals` and `TerminalCalls` produce the same output as on a real pseudoterminal (Linux 6.18, GNU coreutils 9, JDK 21 and 25). Programs using Lanterna 3.1 and JLine 3.30 run.

Simplifications: all processes are in the foreground, Ctrl+Z and Ctrl+S do nothing, Ctrl+\ only applies to programs that handle SIGQUIT, and `\n` always moves to the beginning of a line on the screen.

## Java's file APIs

Supported APIs: `FileInputStream`, `FileOutputStream`, `RandomAccessFile`, `File`, readers and writers, `Files` (read, write, copy, move, walk, list, links, temporary files), `FileChannel` with heap and direct buffers, asynchronous file channels, `SecureDirectoryStream` on Linux, file owners and file stores, `transferTo`, and `FileLock`. Bytes returned by a read are stored into Java's array one at a time, each as a step.

- Users and groups: each machine defines only root and the program's user; other numeric IDs have no name.
- Simplified: a file opened with `ExtendedOpenOption.DIRECT` is read and written through the page cache. The JDK checks sizes and positions as on a real system.
- With [host passthrough](host-passthrough.md), `Files.newDirectoryStream` returns a standard `DirectoryStream`, and looking up another user's name stops the run.

Test programs `Streams` and `Paths` print what OpenJDK 21 prints across three memory models, in 2 mixed orders each, on an ext4 disk with 8-byte pages performing its own steps in between. On `views`, these runs settle every 1,000 steps, so they show older values only from within such a stretch.

## Disks

| Disk | `world.java(...)` | After a power failure |
|---|---|---|
| sure (default) | | nothing is lost: everything is safe at once |
| ext4 | `disk="ext4"` | Linux's ext4 in its default mode |
| btrfs | `disk="btrfs"` | btrfs with its defaults |
| apfs | `disk="apfs"` | macOS's APFS on a drive with a memory of its own |

These disks use 4096-byte pages.

### ext4

- File contents wait as pages. Name and size changes wait in an ordered journal.
- `fsync` makes the file safe along with all earlier changes in the journal.
- After a power failure, a new file can be absent, empty, all zeros at its full size, or whole. An overwrite is old or new, page by page. A rename over an existing name without `fsync` yields the old file, the new file, or zeros, never an empty file.

### btrfs

- A commit makes everything that has arrived safe all at once.
- Between commits, `fsync` makes that one file and its associated names safe, but not earlier changes to other files.
- After a power failure, a page that had not arrived can be zeros if a later page had arrived.

### apfs

- `FileDescriptor.sync`, `MappedByteBuffer.force`, and files opened `"rwd"` or `"rws"` write out only the file's contents. Its new size, its name, and the locations of new pages stay in memory. Data appended to a file and synced is lost if power fails. A mapped file created at its full size earlier and made safe then keeps what was forced.
- `FileChannel.force` (`F_FULLFSYNC`) also writes sizes, names, and page locations for all files, and instructs the drive to write everything it has been given.
- The system also writes sizes, names, and page locations on its own via the `commit` step. On real macOS, this happened every 30 seconds; here it can happen at any time. They go all together, as of one moment.
- What the drive was given is not safe until it has written it, which it does page by page in any order.
- APFS has no open source. The first three behaviours were seen on macOS 26 in a virtual machine, in what it requested from its disk and in what remained after it was killed (confirmed records were missing in 50 of 50 cuts with `FileDescriptor.sync`, and in none of 50 with `force`). What the drive does comes from Apple's manual pages.
- Disabling the [quirk](quirks.md) `macos-sync` makes all of these as safe as `force`.

## The disk's own steps

| Step | What it does |
|---|---|
| `send 0/12` | machine/file: its pages get a location and are sent |
| `page 0/12/0` | a page arrives (apfs: is given to the drive) |
| `commit 0` | the journal's oldest change is safe; btrfs: all that has arrived; apfs: names, sizes, and locations are given to the drive |
| `written 0/7` | apfs only: the drive writes one thing it was given (number 7) |
| `power 0` | the power fails and the machine restarts with its programs |

- `world.possible_steps()` lists the first four steps. `power 0` (`machine.fail_power()`) is possible at any time and is not listed. The wall clock continues; the cycle counter restarts.
- When nothing else can happen, `world.run()` lets the disks perform pending steps before time advances. With `hold=["disk"]`, what programs do not sync stays unsafe until the script runs these steps; Linux gets to it within half a minute.
- `machine.fail_power()` keeps the state where the disk did nothing further.
- `machine.after_power_cuts(directory, max_states=10_000)` returns every outcome a power failure could leave in `directory` right now, regardless of which disk steps came before it, as one dict of paths and contents per outcome. It raises an error if the disk has more than `max_states` states; `representative=True` returns [a subset](../../guides/power-cuts.md#cut-the-power-before-each-file-call) instead. `machine.write_file(path, contents)` places such files on another machine.
- `machine.list_files(directory)` returns each file as data: inode, type, mode, links, size, the pages of the page cache that differ from the disk, and what a power failure at this moment would leave of it (`durable_size`). A path that the program has removed is listed while a power failure would bring it back.
- `machine.look("disk")` prints the same lines, then open files and locks.
- `machine.look("writes")` lists what is written and not yet safe: each thing the disk still has to do, with its step.

The disk models are tested in all interleavings of their steps with a few calls per scenario (about nine scenarios, with small pages), against the outcomes given by ext4's source code and documentation.

## In the middle of a write

On Linux, a read can see part of what another thread is writing in a single call. `thread.step_io(n)` (the step `partly 0/0/2/4096`) performs the next `n` bytes of the read or write the thread stands before, leaving it mid-way:

```java
import java.io.*;
import java.nio.file.*;

public class Tail {
    static final Path LOG = Path.of("log");

    static void write() {
        try (var log = new FileOutputStream("log", true)) {
            log.write(("x".repeat(5999) + "\n").getBytes());   // one line, one call
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    static void read() {
        try {
            String seen = Files.readString(LOG);
            System.out.println(seen.length() + (seen.isEmpty() || seen.endsWith("\n") ? "" : ", half a line"));
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static void main(String[] args) throws IOException {
        Files.createFile(LOG);
        new Thread(Tail::write).start();
        new Thread(Tail::read).start();
    }
}
```

```python
import determino

world = determino.World()
jvm = world.java("classes", "Tail")
writer, reader = jvm.begin_all("Thread-0", "Thread-1")
while not writer.next_step.startswith("write fd"):
    writer.step()
writer.step_io(4096)
reader.run_alone()
print(jvm.console, end="")
```

```text
4096, half a line
```

- A read gets any mixture of old and new pieces as the two calls proceed: `aabbaabbb`.
- While a file grows, it ends on a page boundary in the meantime, a multiple of 4096 bytes.
- Two writes to the same file never mix. Any thread that tries to write, truncate, rename, or delete it waits for the write to finish.
- Threads that read or write at an open file's own position wait for one another.
- `force` and the disk wait only for a page that is half written.
- A program that exits leaves behind what it had written.

Real Linux 6.18 showed all but the last two behaviours (on ext4 and in-memory files): of reads alongside a thread that wrote the same 4096 bytes repeatedly, one in three was a mixture. `world.possible_steps()` does not list these steps because there is one for each byte count. macOS and Windows were not checked, and on those platforms a call is always one step here.

## A full disk

There is always room until the script takes the step `disk-space 0/4`, which leaves machine 0's disk full except for 4 pages of 4096 bytes. `disk-space 0/0` leaves no free pages, and `disk-space 0/-1` ends the limit.

- On Linux, a write that finds room for part of its bytes writes those bytes and reports how many. The next write fails with "No space left on device". Many programs expect only the failure.
- On macOS and Windows, a write that does not fit writes nothing and fails. Windows says "There is not enough space on the disk". `Files.write` still leaves a shorter file, because it writes in pieces of 8 KB.
- On Windows, a longer file takes space even with nothing in it, so `setLength` can fail as well.
- `getFreeSpace` and `getUsableSpace` report how much space is left.
- Starting in Linux 6.16, a long write requests several pages at once and writes nothing if fewer are available. Use `disk-space 0/0` for that case.
- A write into pages the file already has always succeeds. A new directory takes one page. An empty file, a longer file with nothing in it (`setLength`, except on Windows), a link, and another name take no pages.
- Space that is deleted, truncated, or lost in a power failure becomes free again immediately.

The test program `Full` prints what OpenJDK 21 prints on a real ext4 with four free pages (Linux 6.18, `data=journal`, where writes proceed page by page). The rules for macOS and Windows were measured on small, full APFS and NTFS volumes (macOS 15, Windows Server 2025).

Simplified: a real NTFS keeps a file of a few hundred bytes without taking a page, and on a completely full APFS or NTFS volume, new names and moves can fail too.

## A page that is half written

A drive writes a sector whole or not at all, and many drives have 512-byte sectors (eight per page). If power fails while it overwrites a page, some sectors are new and the others are old. On `disk="ext4"`, the step `tear 0/12/3/0/1024` brings this about: for page 3 of file 12, the drive has written bytes 0 to 1024, and not the rest yet.

- The page is still waiting, and `force` has not returned. If `power 0` (`machine.fail_power()`) comes next, the torn page stays as it is.
- Only overwritten pages can tear. A new page appears either whole or as zeros, and btrfs writes every page to a new location. Apple does not say how APFS overwrites file contents, so tearing is not modelled there.
- `after_power_cuts` does not try tearing: it treats pages as whole.

## A drive that refuses a page

On `disk="ext4"`, the step `refuse 0/12/3` makes the drive fail to write page 3 of file 12 the next time it receives it (`machine.look("disk")` shows the inode numbers). It behaves as Linux 6.18 did on a drive made to fail writes:

- `write` and `close` report nothing. The next `force` or `sync` throws ("Input/output error" or `SyncFailedException`), and the one after it succeeds even though the page is not on disk: the kernel does not retry.
- Everyone who had the file open at the time is told once. Anyone who opens it later is told only if nobody was before.
- Programs continue reading what they wrote. After a power failure, an overwritten page has its old contents; a new page is all zeros, and the file keeps its new size.
- A refused new page stays lost: rewriting it lets the next `force` succeed, but the disk still returns zeros for it. This persists until the file is truncated before that page, the page is evicted, or the machine restarts.
- Under memory pressure, a real kernel evicts the page from its page cache. Subsequent reads then see what is on the drive: the old contents, or zeros for a new page. The step `evict 0/12/3` triggers this. A program that reads back its write after a failed `force` can therefore see the new data initially and lose it later.

## A bit that flips on the drive

Stored data can change without a write: a drive returns a bit other than the one it was given. The step `rot 0/12/5/7` flips bit 7 of byte 5 of file 12 on the drive of machine 0. In Python it is `machine.flip_bit("/data/state", 5, 7)`, in Java `machine.flipBit("/data/state", 5, 7)`, and in the debugger `rot /data/state 5 7`.

- Every later read returns the changed byte, and the byte stays changed after a power failure. The kernel reports no error.
- The step applies to a byte whose page is on the drive as programs read it: on a disk without file system rules, any byte of a file; on `disk="ext4"`, a byte whose page is not waiting to be written.
- It is not available on `disk="btrfs"` and `disk="apfs"`. btrfs keeps a checksum of each block and reports a read error for a block that does not match, which is not modelled.
- Simplified: a real kernel can still hold the page in memory and return the old byte until it reads the page from the drive again. Here every read after the step returns the new byte.
- A class that the JVM has loaded is not affected by a change to its class file.

## Time on the disk

By default, calls to the disk take no time of their own. `machine.set_disk_latency(0.05)` (in Java `setDiskLatency`, as a step `disk-latency 0/50000000`) makes each call that waits for the drive take 50 milliseconds of the machine's time:

- `FileChannel.force`, `FileDescriptor.sync`, and `MappedByteBuffer.force`.
- Writes to a file opened with `SYNC` or `DSYNC`, or by `RandomAccessFile` in mode `rws` or `rwd`.

Other reads and writes use the page cache and take no time. `thread.delay(0.05)` (step `delay 0/0/1/50000000`) delays the single call that a thread is about to make, whatever it is: a read, an open, or a name lookup.

- The call takes effect when the delay finishes. If power fails before then, the data is not persisted.
- Concurrent calls from different threads overlap: each takes the full time, as on a drive with a deep queue.
- An interrupt does not end the wait.

`machine.limit_disk_bandwidth(1_000_000)` (in Java `limitDiskBandwidth`, as a step `disk-bandwidth 0/1000000`) limits the drive to one million bytes per second. The same calls then also take the time to write their data:

- A `force` or `sync` writes the file's dirty pages. These are known only on a disk with file system rules: `disk="ext4"`, `"btrfs"`, or `"apfs"`. Without the rules, only the latency counts.
- A write to a file opened with `SYNC` or `DSYNC` writes its own bytes.
- The calls share the drive and are served one after another. A small `force` waits for a large one that began earlier, as when a checkpoint delays a log. The latency is added to each call.
- Simplified: metadata and the journal use no bandwidth, and neither do pages that the kernel writes back by itself.

## A limit on open files

`machine.limit_open_files(64)` (in Java `limitOpenFiles(64)`, as a step `open-files 0/64`) allows each process of the machine 64 open files, sockets, pipes, and selectors, like `ulimit -n 64`. `limit_open_files(None)` restores the usual limit of 1024. Unlike a call that a script makes fail, the limit applies to every call until the program closes something, so a leak shows up as it would in production.

- At the limit, each call fails with "Too many open files": an `IOException`, a `FileNotFoundException`, a `FileSystemException`, or a `SocketException`. A file that the call would have made is not made. The messages on Linux match a real JVM's on Linux 6.18.
- `accept` fails too, and the connection stays in the queue. A server that calls `accept` again at once spins.
- Some objects use several numbers: a selector or a pipe on Linux uses two, and so does a directory stream (`Files.list`, `Files.newDirectoryStream`) until it is closed.
- A limit below what is already open closes nothing. New files open once the process is below the limit.
- The JVM's own files count too, so the number left for the program is smaller. `machine.look("os")` lists what each process has open.
- The JVM can still load the JDK's classes at the limit.
- On Windows, files fail with "The system cannot open the file" and sockets with "Too many open files" or "Too many open sockets". A real Windows has no such setting, and its limit is far higher. The words were not compared with a real Windows, and an open directory stream does not count there.
- On a real Linux, a thread that waits in `accept` already holds the number for the next connection. Here it gets one when the connection arrives.

## The order of a directory's names

`File.list` and `Files.newDirectoryStream` return names in the system's order, which is not sorted. A program that needs a specific order must sort them:

- On Linux, the order differs from disk to disk. Here names are sorted unless the machine has a `seed`: another seed gives another order. A run or two with a seed exposes a program that relies on directory order. A world's second machine already has a seed of its own.
- On macOS, it is APFS's own order, computed from a sum over each name. It was checked against real APFS with ten names.
- On Windows, NTFS sorts names and treats uppercase and lowercase letters alike.

## Watching a directory

`WatchService` works on Linux using the kernel's inotify as of 6.18:

- An event identical to the last pending event is not reported again. After 16384 pending events, only `OVERFLOW` is reported.
- `Files.writeString` on a new file produces a `CREATE` and a `MODIFY`. The service's own thread can hand them over together or one by one depending on when it runs, as decided by the schedule the script chooses.
- A change is reported under the name the file was opened by, even if it has other names, or the name it was renamed to since.
- Stores through a mapped file are not reported at all, as on real Linux.
- `machine.look("net")` shows what is watched and how many events are waiting.

On macOS, Java polls the directory every 2 seconds of machine time instead. For Windows, see [windows.md](windows.md#watching-a-directory).

## File locks

`FileLock` works between processes. On Linux and macOS, a lock belongs to the process, is lost when the process closes anything it has open for that file, and blocks only callers that ask for a lock. Of two processes that would wait for each other, the second receives "Resource deadlock avoided". `machine.look("disk")` shows who holds and who wants each lock. Windows differs; see [windows.md](windows.md).

## Mapped files

`FileChannel.map`:

- A mapping and its file share the same pages: a store is in the file, and in every other process that mapped it, on the step in which it reaches memory. On `x86`, a store waiting in a thread's buffer is not in the file yet.
- A thread of another process can still load the value from before that step, wherever the processor allows it for two threads of one process. On `arm`, `power`, and `views`, `load_older` (step `older`) does this: a reader can see a flag that another process stored and then data from before the flag, unless it loads the flag with `getAcquire` or stronger. `x86` keeps the order of loads.
- After a system call, a thread sees all that other processes had stored to mapped files by then: the lock of a file, or a message in a socket, orders the stores before it. This is stricter than the processors' rules for calls that share nothing, such as `getpid`.
- Simplified, once two processes have mapped a file: a compare-and-swap in a mapped file is one step on `arm`, on `power` a store to a mapped file reaches all threads at once, and on `views` the stores of other processes are seen in the order in which they were made once a load acquires one of them.
- What a call writes to the file is in the memory of all processes that mapped it.
- `force` makes the pages of its range safe, and no others; unforced pages reach disk like any other contents.
- Any thread that truncates a file or removes a mapping waits until none of the process's threads has anything on its way to memory: the kernel interrupts every processor running the process.
- An access past the end of the file's last page throws `InternalError` at once, whereas a real JVM may continue for a few instructions. An access to a mapping that was removed stops by name.

## Devices

`/dev/null`, `/dev/zero`, `/dev/full`, `/dev/random`, and `/dev/urandom` exist as on Linux. The last two return the machine's random bytes.

## Orders that can be shown

- `RandomAccessFile.setLength` makes several system calls, so a read by another thread in between is undone and reads the same byte twice (`Lengths`).
- A program saves its state by writing a file and renaming it over the old one. After a power failure at any point of its save where the disk differs, it reads the old or new state if it called `force` (`Careful`), and can read zeros if it did not (`Careless`).

## Not modelled, or simpler

- Symbolic links exist on all three systems, each with its own rules and messages: the test program `LinkFacts` prints what real JVMs printed on Ubuntu 24.04, macOS 15, and Windows Server 2025. [Windows's links](windows.md#symbolic-links) differ most. After a power failure, a link exists with its target or not at all. In what `after_power_cuts` returns, a link is a file with its target as its contents, and becomes an ordinary file if put on a disk again.
- Relative paths start at `/`.
- A system call is one step, except for a read or write of a file on Linux that a script runs [in parts](#in-the-middle-of-a-write). Copies within the kernel (`transferTo`) are always one step.
- A write writes everything unless the disk is [full](#a-full-disk), and a read returns all available bytes.
- A page is half written at a failure only [if a script says so](#a-page-that-is-half-written), and only on ext4.
- A [full disk](#a-full-disk) exists only on Linux, and a store in a mapped file always finds room.
- Several buffers in one call (`FileChannel.write(ByteBuffer[])`, `read(ByteBuffer[])`) execute as one step together.
- File numbers 0, 1, and 2 are not actually closed by Java's `close`.
- Mapped files: one process maps all regions of a file at one address; a private mapping is a copy of what the file held at the time; `MAP_SYNC` is refused, as on systems without persistent memory.

In the code: `crates/disk/src/lib.rs`, `crates/disk/src/btrfs.rs`, `crates/disk/src/apfs.rs`, `src/os/mod.rs`, `crates/jvm/src/jvm/native/files.rs`, `crates/jvm/src/jvm/native/sys.rs`, `src/os/locks.rs`, `src/os/mapped.rs`, `src/os/inotify.rs`.
