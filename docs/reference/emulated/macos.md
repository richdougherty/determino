# macOS

With `jdk="DIRECTORY"` set to a JDK for macOS, the machine acts as a Mac.

## Which machine

- Only the class files (`lib/modules`) are read, so this works on Linux.
- You can choose any memory model. Mac processors are ARM, so `memory="arm"` is a good fit.
- Page size is 16 KB with an ARM memory model and 4 KB with others, regardless of which processor the JDK targets.
- Error numbers inside the machine use Linux names; Java receives macOS error numbers and messages.

## Selectors and sockets

- Selectors use kqueue with separate entries for reading and writing, processed in turn. `machine.look("net")` shows them.
- Buffer sizes, data capacities, and listening socket queue lengths match measurements on real Macs or values in the kernel source.
- A program can request at most 6,710,884 bytes for a socket's buffer, and a TCP socket has at least 1,024 bytes for receiving.
- Connecting to port 0 fails with "Can't assign requested address". Connecting to a file that is not a socket fails with "Socket operation on non-socket".
- A Unix domain socket (with a path) holds 8,192 bytes. A pipe holds 65,536 bytes, and a write of up to 512 bytes is written completely or not at all.
- A listener's backlog is exact and at most 128. A connection to a full listener with a path is refused immediately (on Linux it waits).
- Any program can bind a port below 1024 on all addresses (`0.0.0.0`), but binding a single address such as loopback fails with "Permission denied". On Linux and Windows, the model allows a program to bind any port.
- A datagram counts as 48 bytes more than its own size against `SO_RCVBUF`, and many small datagrams fill kernel memory before reaching that limit.
- After `shutdownInput`, the next bytes that arrive end the connection with a reset, so the peer's subsequent write fails with "Broken pipe". On Linux and Windows, those bytes are discarded and the connection continues.
- Temporary ports start at 49152. The network interfaces are `lo0` and `en0`.

## Files

- File names are matched case-insensitively and with accents either composed or decomposed. A file keeps the name as it was first given. Renaming a file to the same name in a different case succeeds.
- `ß` and `ss` are treated as the same name, as are `ﬁ` and `fi`: this is Unicode full case folding, as observed on macOS 26.6.
- `Path.toRealPath` goes through a path name by name, so `a.txt/.` and `a.txt/../b.txt` resolve although no file can be opened by such a path.
- A file name has at most 255 UTF-16 code units, so a character such as 😀 counts as two. A path has at most 1,023 bytes.
- `/tmp`, `/var`, and `/etc` are links into `/private`, so `/tmp/x` resolves to `/private/tmp/x` as a canonical or real path.
- `Files.copy` with `COPY_ATTRIBUTES` creates a clone (`clonefile`).
- File locks belong to the process, as on Linux ([files.md](files.md#file-locks)).
- Select the disk that behaves like APFS with `disk="apfs"` ([files.md](files.md#apfs)).

## Time

- `System.nanoTime` uses HotSpot's macOS implementation: it never returns less than it has returned to any thread, by swapping the new time into one shared location. That swap is a barrier. Under an ARM memory model, if time has moved forward, a store before `System.nanoTime` is visible before a load after it executes; on Linux, the store can still happen later.
- Timed waits (`park`, `Object.wait`, `sleep`) are computed against the wall clock and then converted back into a duration. If the clock is changed between those two readings, the wait is shorter or longer; `sleep` checks and continues.
- `parkUntil` ignores clock changes made while parked (on Linux it heeds them).

## Tests

A 178-line probe of file behaviour matched a real Mac on both JDK 21 and JDK 25, except for the version line and shortened long paths. The tests require macOS JDKs (Temurin builds were used), specified by `JDK21_MAC` and `JDK25_MAC`.

## Not modelled, or simpler

- Files can be created in `/`, which is read-only on a real Mac: a program starts in `/` and writes there when given a name without a directory.
- The keychain `KeyStore`, the UTI file type detector, and the macOS locale settings provider stop the run by name.
- Letters newer than Unicode 15 fold only to themselves. On a real Mac, this was seen for five of them.
- A real Mac rejects a name containing an unassigned Unicode character.
- A selector reports "can write" as soon as 2,048 bytes are free, whereas real Macs were observed to wait until about 262,144 bytes had been read.

In the code: `crates/disk/src/system.rs`, `crates/guest/src/net/sockets/kqueue.rs`, `crates/disk/src/letters.rs`; tests in `tests/mac.rs`.
