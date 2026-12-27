# macOS

With `jdk="DIRECTORY"` of a JDK for macOS, the machine is a Mac.

## Which machine

- Only the class files (`lib/modules`) are read, so this works on a computer with Linux.
- Any memory model can be chosen. A Mac's own processors are ARM, so `memory="arm"` suits.
- A page is 16 KB with an ARM memory, 4 KB with the others, whatever processor the JDK is for.
- Error numbers inside the machine are Linux's names; Java is given the Mac's numbers and words.

## Selectors and sockets

- Selectors use kqueue: separate entries for reading and writing, taken in turn. `machine.look("net")` shows them.
- Buffer sizes, how much fits and queue lengths of listening sockets are as measured on real Macs, or as the kernel's
  source has them.
- At most 6,710,884 bytes can be asked for as a socket's room, and a TCP socket has at least 1,024 to receive.
- A connect to port 0 fails with "Can't assign requested address", and one to a file that is no socket with "Socket
  operation on non-socket".
- A socket with a path (Unix domain) holds 8,192 bytes. A pipe holds 65,536 bytes, and a write of up to 512 bytes goes
  in whole or not at all.
- A listener's backlog is exact, at most 128. A connection to a full listener with a path is refused at once (on Linux
  it waits).
- A port below 1024 can be had by anyone at all addresses (`0.0.0.0`), but not at one, such as the loopback: "Permission
  denied". On Linux and Windows the model lets a program have any port.
- A datagram counts 48 bytes more than it has against `SO_RCVBUF`, and many small ones fill the kernel's memory before that.
- After `shutdownInput` the next bytes that arrive end the connection with a reset, so the other end's write after that fails
  with "Broken pipe". On Linux and Windows they are thrown away, and the connection goes on.
- Temporary ports start from 49152. The interfaces are `lo0` and `en0`.

## Files

- Names are found whatever the case of their letters, and with accents joined or apart. A file keeps the name as it was
  first given. Renaming to the same name in another case works.
- `ß` and `ss` are one name, and so are `ﬁ` and `fi`: Unicode's full case folding, as seen on macOS 26.6.
- A name has at most 255 UTF-16 units, so a character such as 😀 counts for two; a path has at most 1,023 bytes.
- `/tmp`, `/var` and `/etc` are links into `/private`, so `/tmp/x` is `/private/tmp/x` as a canonical or real path.
- `Files.copy` with `COPY_ATTRIBUTES` makes a clone (`clonefile`).
- File locks belong to the process, as on Linux ([files.md](files.md#file-locks)).
- The disk that behaves like APFS is chosen with `disk="apfs"` ([files.md](files.md#apfs)).

## Time

- `System.nanoTime` is HotSpot's version for macOS: it never says less than it has said to any thread, by swapping the
  new time into one shared place. That swap is a barrier. So with an ARM memory, a store before it is seen before a
  load after it acts, if time has moved on; on Linux the store can still come later.
- Timed waits (`park`, `Object.wait`, `sleep`) are computed against the wall clock and then turned back into a length.
  If the clock is set between those two readings the wait is shorter or longer; a `sleep` checks and goes on.
- `parkUntil` does not heed a clock set while it is parked (on Linux it does).

## Tests

A probe of 178 lines on file behaviour gave the same as a real Mac on both 21 and 25, apart from the version line and
shortened long paths. The tests need macOS JDKs (Temurin's were used), given by `JDK21_MAC` and `JDK25_MAC`.

## Not modelled, or simpler

- Files can be made in `/`, which is read-only on a real Mac: a program starts there, and writes there when it gives a
  name without a directory.
- The keychain's `KeyStore`, the UTI file type detector and macOS's own locale settings provider stop the run by name.
- Letters newer than Unicode 15 fold only to themselves. On a real Mac that was so for five of them.
- A real Mac refuses a name with a character that Unicode hasn't assigned.
- A selector says "can write" as soon as 2,048 bytes are free, where real Macs were seen to wait until about 262,144
  bytes had been read.

In the code: `src/os/system.rs`, `src/os/kqueue.rs`, `src/disk/letters.rs`; tests in `tests/mac.rs`.
