# Windows

With `jdk="DIRECTORY"` of a JDK for Windows, the machine is a Windows 11 machine. JDK 21 and 25 for Windows work (x64
class files were tried).

## Files

- There is one drive, `C:`. Paths may use `\` or `/`, a drive letter or `\\?\`.
- Names keep their case but are found by any case. Dots and spaces at the end of a name are dropped. The characters
  `<>"|?*:` are refused.
- `NUL` is the null device in every directory. Other old device names (`CON`, `COM1`) are ordinary names, as on
  Windows 11.
- Files and directories keep the attributes read-only, hidden, system and archive. A hidden or system file isn't made
  anew over itself: `FileOutputStream` is refused it.
- An open file cannot be deleted, moved or replaced unless whoever opened it allowed that (`java.io` does not,
  `java.nio.file` does). A mapped file cannot be cut or replaced. A directory with open files in it cannot be moved.
- Error numbers and words are Windows's own.

## Locks

Locks on parts of a file belong to whoever opened it, and also hinder others from reading and writing there. This, and
what a read-only file refuses, follow the JDK's source and Windows's documentation; no real Windows was asked.

## Power failures

`FileDescriptor.sync`, `"rwd"`, `FileChannel.force` and `MappedByteBuffer.force` all end in Windows's one flush, which
has the drive write, so all of them outlast a power failure. What is not flushed is lost as our Linux disk loses it
(the default disk, or ext4's rules with `disk="ext4"`), not by NTFS's own rules.

## Sockets

- A listener with a backlog of n lets in n that wait; the next is refused at once (on Linux it waits).
- The sender keeps 64 KB and the receiver holds 384 KB.
- A long write waits until less than 64 KB of it are left; a real one until the other side has all.
- After a reset, what had arrived is lost.
- When a socket is closed with something unread, the other side first gets the end, then a reset.
- Closing wakes threads that sleep in a call about that socket.
- UDP lets a datagram in as long as less than 64 KB wait for the receiver, however long it is, and drops the rest. An empty
  one counts 104 bytes. A datagram to a port with nobody is told only to a connected socket.

## Selectors and asynchronous channels

- Selectors use Windows's own way (`WEPoll`). Opening one takes tens of millions of steps here: the JDK looks for a
  random-number algorithm that Windows does not have and loads all security providers. A real JDK does that too.
- Asynchronous channels use completion ports; `machine.look("net")` shows them and what was begun. This follows the
  JDK's source and Windows's documentation; no real Windows was asked.

## Time

The kernel ends timed waits by a clock that steps 64 times a second (every 15.6 ms). So a timed park or `Object.wait`
can end before its time by `nanoTime`. This was seen on real Windows: up to 0.92 ms early when 1 ms was asked, and
50 ms early when 1 s was asked.

- The step `early 0/0/1` (machine/process/thread) does this, by up to 15.6 ms. `world.run()` never takes it by itself.
- `Thread.sleep` is never short.
- `LockSupport.parkUntil` with a time that is over leaves the permit, so the next `park` returns at once. This was seen
  on real Windows too; on Linux and macOS the permit is taken, as the documentation says.
- Our model cannot reproduce the 50 ms.

## Streams

`a:b` is a second content `b` of the file `a`, or of a directory. `UserDefinedFileAttributeView` keeps a program's
attributes there, and `FileOutputStream` can write to one by its path (`Path` refuses the colon). Each is opened, shared
and measured as a file of its own. `Files.copy` and a move take them along, and they go with the file. A file can't be
deleted while `java.io` has one of its streams open.

That `new FileOutputStream("a:b")` makes the file `a` was seen on a real Windows 11. The rest is as Microsoft's pages
say.

## Watching a directory

`WatchService` works by `ReadDirectoryChangesW` and tells what it told on a Windows Server 2025, step by step:

- That a file was written to is told when it is flushed or closed, not by the write. `Files.write` gives two `MODIFY`: for the file that is emptied, and for the close.
- A rename is a `DELETE` and a `CREATE`. With `REPLACE_EXISTING` the old file's `DELETE` comes first and a `MODIFY` last. Another case of the same name is not told.
- That a directory below has changed is told late: when a next file is made or opened to be written in it, after a file in it was renamed, or before it is deleted. No page of Microsoft's says so. It is the rule that fits what was seen.
- What happens before the program asks again is kept, up to 16 KB. If it is more, all of it is lost and there is one `OVERFLOW`.
- With `ExtendedWatchEventModifier.FILE_TREE` names come as `sub\f`.
- Whoever deletes the watched directory ends the watch: a key without events, and `reset` is false.

Simple: what comes and goes of a file's streams is not told, nor is a store through a mapped file.

## Held against a real Windows

A Windows Server 2025 on x86, with JDK 21.0.13 and 25.0.5: `WatchedSteps`, 69 lines about `WatchService`. All are equal; its last section, on renames, isn't among them and was put together from what another program was told there.

A virtual machine with Windows 11 on ARM, with JDK 21.0.13 and 25.0.5:

| Test program | Covers | Result |
|---|---|---|
| `OpenFiles`, 177 lines | open files and odd names | all equal on both versions; one name is shown in full where the real record shortens it |
| `Winsock`, 27 lines | closes, resets, full queues, datagrams | written after behaviours measured there with other programs; its expected file is this model's output, and each behaviour in it was seen on the real one |
| `Sockets` | sockets | its expected file for Windows is this model's output; only parts of it were seen on a real one |

The tests need Windows JDKs with `lib/modules` and `conf`, given by `JDK21_WINDOWS` and `JDK25_WINDOWS`.

## Not modelled, or simpler

These stop the run by name:

- access control lists and owners;
- symbolic links and junctions;
- Windows's own locale data, its DNS configuration and NTLM.

Also:

- A long write waits only until less than 64 KB of it are left, where a real one waits until the other side has all.
- What is written to a stream (`a:b`) doesn't change the time of file `a`.
- Cancelling a file copy is not heard.
- With asynchronous channels, a file is read or written before the call returns and only its outcome comes later; what
  a socket is to send is taken from memory at once.
- NTFS's own crash rules are not modelled.

In the code: `src/os/windows.rs`, `src/disk/streams.rs`, `src/jvm/native/windows.rs`, `src/os/ports.rs`, `src/os/reports.rs`, `src/os/locks.rs`; tests in `tests/windows.rs`.
