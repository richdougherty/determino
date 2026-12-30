# Windows

With `jdk="DIRECTORY"` set to a Windows JDK, the machine is a Windows 11 machine. JDK 21 and 25 for Windows work (x64 class files were tried).

## Files

- There is one drive, `C:`. Paths can use `\` or `/`, a drive letter, `\\?\`, `\\.\`, or the drive's share, `\\localhost\C$\`.
- Paths are normalized as text before any file lookup, as Win32 does: `missing\..\a.txt` and `a.txt\.` both open `a.txt`. All trailing dots and spaces are dropped from the last name in a path, and one trailing dot from each name before it. Paths that start with `\\?\` are not normalized.
- Names keep their case, and lookups match any case using NTFS's own table of letters: `É` matches `é`, but `ſ` does not match `s`, `ı` does not match `i`, and `ß` does not match `ss`. The characters `<>"|?*:` are rejected.
- `name::$DATA` is a file's contents, `name:other` is an alternate stream, and `name::$INDEX_ALLOCATION` is a directory.
- Files whose names do not fit 8.3 also have a short name, such as `LONGER~1.HTM` for `longer-name.html`. Short names are numbered by the age of the files in the directory, as if no file had been deleted or renamed. Directory listings do not contain them.
- `File.getCanonicalPath` rejects names that contain `:` or end in more than one dot, and returns `\\.\NUL` for the null device.
- `NUL` is the null device in every existing directory. Other old device names (`CON`, `COM1`) are ordinary names, as on Windows 11.
- Files and directories keep the read-only, hidden, system, and archive attributes. A hidden or system file is not recreated over itself: `FileOutputStream` is rejected on it.
- An open file cannot be deleted, moved, or replaced unless whoever opened it allowed that (`java.io` does not, `java.nio.file` does). A mapped file cannot be truncated or replaced. A directory containing open files cannot be moved.
- Error numbers and messages are Windows's own.

## Symbolic links

- A link records whether it leads to a directory. `Files.createSymbolicLink` looks at the target to find out, so a link created before its target directory exists is a link to a file. Paths through it still work (`late\x`), but the link itself then cannot be opened or listed, and `Files.exists` returns false.
- A link's size is 0 and it has no `fileKey`. A chain of links that never ends fails with "The name of the file cannot be resolved by the system".
- `File.getCanonicalPath` resolves links in JDK 25 but not in JDK 21.
- Any program may create links, as an administrator may on a real system. On most desktops the call fails instead; `thread.fail("ENOPRIVILEGE")` [causes that](../../guides/failures.md#fail-reads-writes-and-other-system-calls).
- Copying a link itself (`NOFOLLOW_LINKS`) is one step.

The test program `FileNames` opens and resolves files by 32 names, and prints what JDK 21 and 25 printed on Windows Server 2025. These details still differ: the size of a directory is 0 (NTFS reports 4096 for some), a junction cannot be created, and `Path.toRealPath` of a path that starts with `\\localhost\C$\` gives the path on `C:`.

The 176 lines that the test program `LinkFacts` prints match what JDK 21 and 25 printed on Windows Server 2025.

## Locks

Locks on parts of a file belong to whoever opened it, and they also block others from reading and writing there. This, and what a read-only file rejects, follow the JDK source and Windows documentation; no real Windows was checked.

## Power failures

`FileDescriptor.sync`, `"rwd"`, `FileChannel.force`, and `MappedByteBuffer.force` all end in Windows's single flush, which writes to the drive, so all of them survive a power failure. Unflushed data is lost as our Linux disk loses it (the default disk, or ext4 rules with `disk="ext4"`), not by NTFS's own rules.

## Sockets

- A listener with a backlog of n allows n waiting connections; the next is refused immediately (on Linux it waits).
- The sender buffers 64 KB and the receiver buffers 384 KB.
- A large write waits until less than 64 KB of it remain; a real write waits until the other side has all of it.
- After a reset, data that had already arrived is lost.
- When a socket is closed with unread data, the other side first receives end-of-stream, then a reset.
- Closing a socket wakes threads sleeping in a call on that socket.
- UDP accepts an incoming datagram, regardless of its size, as long as less than 64 KB wait for the receiver, and drops the rest. An empty datagram counts as 104 bytes. A datagram to an unbound port is reported only to a connected socket.

## Selectors and asynchronous channels

- Selectors use Windows's `WEPoll` mechanism. Opening one takes tens of millions of steps here: the JDK looks for a random-number algorithm that Windows does not have and loads all security providers. A real JDK does that too.
- Asynchronous channels use completion ports; `machine.look("net")` shows them and what was begun. This follows the JDK source and Windows documentation; no real Windows was checked.

## Time

The kernel ends timed waits on a clock that ticks 64 times a second (every 15.6 ms). So a timed park or `Object.wait` can end early according to `nanoTime`. This was observed on real Windows: up to 0.92 ms early when 1 ms was requested, and 50 ms early when 1 s was requested.

- The step `early 0/0/1` (machine/process/thread) triggers an early wakeup of up to 15.6 ms. `world.run()` never takes this step by itself.
- `Thread.sleep` is never short.
- `LockSupport.parkUntil` with a deadline already past leaves the permit, so the next `park` returns immediately. This was observed on real Windows too; on Linux and macOS the permit is taken, as the documentation states.
- Our model cannot reproduce the 50 ms early wakeup.

## Streams

`a:b` is a second content `b` of the file `a`, or of a directory. `UserDefinedFileAttributeView` stores a program's attributes there, and `FileOutputStream` can write to one by its path (`Path` rejects the colon). Each stream is opened, shared, and measured as a file of its own. `Files.copy` and moves carry them along, and deleting the file removes them. A file cannot be deleted while `java.io` has one of its streams open.

That `new FileOutputStream("a:b")` creates the file `a` was observed on a real Windows 11. The rest follows Microsoft's documentation.

## Watching a directory

`WatchService` works through `ReadDirectoryChangesW` and reports what was observed on Windows Server 2025, step by step:

- Writes to a file are reported when it is flushed or closed, not by the write call. `Files.write` produces two `MODIFY` events: one when the file is emptied, and one on close.
- A rename produces a `DELETE` and a `CREATE`. With `REPLACE_EXISTING`, the old file's `DELETE` comes first and a `MODIFY` comes last. Renaming to another case of the same name is not reported.
- Changes in a subdirectory are reported late: when the next file is created or opened for writing in it, after a file in it was renamed, or before it is deleted. No Microsoft documentation states this; it is the rule that fits what was observed.
- Events before the program polls again are buffered up to 16 KB. If the buffer overflows, all of it is lost and there is one `OVERFLOW` event.
- With `ExtendedWatchEventModifier.FILE_TREE`, names are reported as `sub\f`.
- Deleting the watched directory ends the watch: the key has no events, and `reset` returns false.

Simplified: changes to a file's streams are not reported, nor are stores through a mapped file.

## Compared against real Windows

A Windows Server 2025 on x86, with JDK 21.0.13 and 25.0.5: `WatchedSteps`, 69 lines about `WatchService`. All match; its last section, on renames, is not among those 69 lines and was put together from what another program observed there.

A virtual machine with Windows 11 on ARM, with JDK 21.0.13 and 25.0.5:

| Test program | Covers | Result |
|---|---|---|
| `OpenFiles`, 177 lines | open files and odd names | all match on both versions; one name is shown in full where the real record shortens it |
| `Winsock`, 27 lines | closes, resets, full queues, datagrams | written from behaviours measured there with other programs; its expected file is this model's output, and each behaviour in it was observed on real Windows |
| `Sockets` | sockets | its expected file for Windows is this model's output; only parts of it were observed on real Windows |

The tests need Windows JDKs with `lib/modules` and `conf`, specified by `JDK21_WINDOWS` and `JDK25_WINDOWS`.

## Not modelled, or simpler

These stop the run by name:

- access control lists and owners;
- junctions;
- Windows's own locale data, its DNS configuration, and NTLM.

Also:

- A large write waits only until less than 64 KB of it remain, whereas a real write waits until the other side has all of it.
- Writing to a stream (`a:b`) does not change the timestamp of file `a`.
- Cancelling a file copy is ignored.
- With asynchronous channels, a file is read or written before the call returns and only its outcome arrives later; what a socket is to send is taken from memory immediately.
- NTFS's own crash rules are not modelled.

In the code: `src/os/windows.rs`, `crates/disk/src/windows.rs`, `crates/disk/src/streams.rs`, `crates/jvm/src/jvm/native/windows.rs`, `src/os/completion_ports.rs`, `src/os/directory_changes.rs`, `src/os/locks.rs`; tests in `tests/windows.rs`.
