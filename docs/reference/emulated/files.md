# Files and disks

Each machine has a disk of inodes and an operating system that behaves as Linux does, under the JDK's own file
classes, which run unmodified down to their native methods.

## The file system

- Inodes: a file lives as long as it has a name or somebody has it open.
- Directories, hard links, rename, permission bits (only the owner's are checked) and times of last change.
- The JDK's classes are a read-only part under `/jdk`. The program's files are under `/app`.

## The operating system

- A process has numbers that lead to the machine's open files, each with a position. The lowest free number is given,
  at most 1,024. Flags and error names are Linux's.
- The console can be read: `machine.type("text")`, the step `type 0 TEXT`, types a line, and a read waits for it.
  `machine.console` is what was written.
- Random bytes come from the machine: the same in every run unless a seed sets another
  ([jvm.md](jvm.md#what-java-leaves-open)).

## Java's file APIs

`FileInputStream`, `FileOutputStream`, `RandomAccessFile`, `File`, readers and writers, `Files` (read, write, copy,
move, walk, list, links, temporary files), `FileChannel` with heap and direct buffers, asynchronous file channels,
owners and stores of files, `transferTo` and `FileLock`. Bytes that a read gives are stored into Java's array one at a
time, each a step.

Test programs `Streams` and `Paths` print what OpenJDK 21 prints, on three memory models, in 2 mixed orders each, on an
ext4 disk with 8-byte pages doing its own steps in between. On `views` these runs settle every 1,000 steps, so they show
older values only from within such a stretch.

## Disks

| Disk | `world.java(...)` | After a power failure |
|---|---|---|
| sure (default) | | nothing is lost: everything is safe at once |
| ext4 | `disk="ext4"` | Linux's ext4 in its default mode |
| btrfs | `disk="btrfs"` | btrfs with its defaults |
| apfs | `disk="apfs"` | macOS's APFS on a drive with a memory of its own |

The pages of these disks are 4096 bytes.

### ext4

- Contents wait as pages. Changes of names and sizes wait in an ordered journal.
- `fsync` makes the file safe, and with it all earlier changes in the journal.
- After a failure a new file can be absent, empty, all noughts at its full size, or whole. A write in place is old or
  new page by page. A rename over an existing name without `fsync` gives the old, the new or noughts, never an empty
  file.

### btrfs

- A commit makes everything safe that has arrived, all at once.
- Between commits `fsync` makes that one file safe, and names that go with it, but not what was done to other files
  before.
- After a failure a page that had not arrived can be noughts, if a later one had.

### apfs

- `FileDescriptor.sync`, `MappedByteBuffer.force` and files opened `"rwd"` or `"rws"` write out a file's contents and
  nothing else. Its new size, its name and the places of new pages stay in memory. So what was added to a file and
  synced is lost if the power fails. A mapped file made at its full size before, and safe then, keeps what was forced.
- `FileChannel.force` (`F_FULLFSYNC`) also writes sizes, names and places, of all files, and makes the drive write all
  it has been given.
- The system writes sizes, names and places by itself, too: the step `commit`. A real one did so every 30 seconds; here
  it can come at any time. They go all together, as of one moment.
- What the drive was given is not safe until it has written it, which it does in any order, page by page.
- APFS has no open source. The first three were seen on macOS 26 in a virtual machine: in what it asked of its disk, and
  in what was left after it was killed (confirmed records were missing in 50 of 50 cuts with `FileDescriptor.sync`, in
  none of 50 with `force`). What the drive does is from Apple's manual pages.
- The [quirk](quirks.md) `macos-sync`, if switched off, makes all of these as safe as `force`.

## The disk's own steps

| Step | What it does |
|---|---|
| `send 0/12` | machine/file: its pages get a place and are sent |
| `page 0/12/0` | a page arrives (apfs: is given to the drive) |
| `commit 0` | the journal's oldest change is safe; btrfs: all that has arrived; apfs: names, sizes and places are given to the drive |
| `written 0/7` | apfs only: the drive writes one thing it was given (number 7) |
| `power 0` | the power fails and the machine starts again with its programs |

- `world.can()` lists the first four. `power 0` (`machine.fail_power()`) is possible at any time and is not listed. The
  wall clock goes on; the cycle counter starts again.
- `world.run()` lets the disks do what waits when nothing else can happen, before time goes by. With `hold=["disk"]`,
  what programs do not sync stays unsafe until the script takes these steps; Linux gets to it within half a minute.
- `machine.fail_power()` keeps the state where the disk did nothing more.
- `machine.after_power_cuts(directory, most=10_000)` gives all that a power failure could leave in the directory now,
  whichever of the disk's steps came before it: one dict of paths and contents for each. It is an error if the disk has
  more states than `most`. `machine.put(path, contents)` places such files on another machine.
- `machine.look("disk")` shows files, open files and what is not safe yet.

The disk models are tested in all interleavings of their steps with a few calls in each scenario (nine scenarios or so,
small pages), against the outcomes that ext4's sources and documentation give.

## A full disk

There is always room until the script takes the step `room 0/4` (Linux only): machine 0's disk is full but for 4 pages of
4096 bytes. `room 0/0` leaves none, and `room 0/-1` ends it.

- A write that finds room for a part of its bytes writes these and says how many. The next one fails with "No space left
  on device". Many programs only expect the second.
- Linux from 6.16 on asks for several pages at once for a long write, and writes nothing if there are fewer. For that
  take `room 0/0`.
- A write into pages that the file already has always goes. A new directory takes a page. An empty file, a longer file
  with nothing in it (`setLength`), a link, and another name take none.
- What is deleted, cut off, or lost in a power failure is free again at once.

The test program `Full` prints what OpenJDK 21 prints on a real ext4 with four free pages (Linux 6.18, `data=journal`,
where it goes page by page).

## A drive that refuses a page

On `disk="ext4"` the step `refuse 0/12/3` makes the drive fail to write page 3 of file 12 the next time it gets it
(`machine.look("disk")` shows the numbers). It behaves as Linux 6.18 did on a drive that was made to do so:

- `write` says nothing of it, nor does `close`. The next `force` or `sync` throws ("Input/output error", or
  `SyncFailedException`), and the one after it succeeds, though the page is not on the disk: the kernel does not try
  again.
- Everyone who had the file open then is told once. Who opens it later is told only if nobody was before.
- Programs go on reading what they wrote. After a power failure the page has its old contents; a new one is all noughts,
  and the file has its new size.
- A new page that was refused stays lost: if it is written again, the next `force` succeeds, but the disk still gives
  noughts for it. On the real one that ended when the page had left memory or the file was cut before it; here only a
  cut or a new start ends it.

## File locks

`FileLock` works between processes. On Linux and macOS a lock belongs to the process, which loses it when it closes
anything it has open for that file, and it hinders only those who ask for one. Of two processes that would wait for
each other, the second gets "Resource deadlock avoided". `machine.look("disk")` shows who has and who wants which.
Windows differs: see [windows.md](windows.md).

## Mapped files

`FileChannel.map`:

- A mapping and its file are the same pages: a store is in the file, and in every other process that has mapped it,
  with the step in which it reaches memory. So on `x86` a store that waits in a thread's buffer is not in the file yet.
- What a call writes to the file is in the memory of all who mapped it.
- `force` makes the pages of its part safe, and no others; what is not forced is on its way like any contents.
- Whoever cuts a file short, or takes a mapping away, waits until none of the process's threads has anything on its way
  to memory: the kernel interrupts every processor that runs the process.
- An access past the end of the file's last page throws `InternalError` at once, where a real JVM may go on for a few
  instructions. An access to a mapping that was taken away stops by name.

## Devices

`/dev/null`, `/dev/zero`, `/dev/full`, `/dev/random` and `/dev/urandom` are there, as on Linux. The last two give the
machine's random bytes.

## Orders that can be shown

- `RandomAccessFile.setLength` is several system calls, so a read by another thread in between is undone and it reads
  the same byte twice (`Lengths`).
- A program saves its state by writing a file and renaming it over the old one. After a power failure at any point of
  its save where the disk differs, it reads old or new state if it called `force` (`Careful`), and can read noughts if
  it did not (`Careless`).

## Not modelled, or simpler

- Symbolic links are there on Linux and macOS, not on Windows. After a power failure a link is there with its target or not
  at all. In what `after_power_cuts` gives, a link is a file with its target as its contents,
  and an ordinary file if that is put on a disk again.
- Relative paths start at `/`.
- Each system call is one step, so our model cannot reproduce a read that sees half of a write.
- A write writes everything, unless the disk is [full](#a-full-disk), and a read gives all there is.
- No page is half written at a failure.
- A [full disk](#a-full-disk) is there only on Linux, and a store in a mapped file always finds room.
- Several buffers in one call (`FileChannel.write(ByteBuffer[])`, `read(ByteBuffer[])`) are one step together.
- File numbers 0, 1 and 2 are not really closed by Java's `close`.
- `WatchService` stops by name.
- Mapped files: one process has all that it maps of a file at one address; a private mapping is a copy of what the file
  held then; `MAP_SYNC` is refused, as it is without persistent memory.

In the code: `src/disk/mod.rs`, `src/disk/btrfs.rs`, `src/disk/apfs.rs`, `src/os/mod.rs`, `src/jvm/native/files.rs`, `src/os/sys.rs`,
`src/os/locks.rs`, `src/os/mapped.rs`.
