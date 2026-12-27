# Changes

## 0.7.1-alpha.1, not yet released

- Machines of 32 bits, x86 and ARM: `bits=32`, or a JDK for 32-bit x86. A plain `long` goes in two halves there. `armv7` is an ARM processor where a store can reach one thread before another.
- Symbolic links, on Linux and macOS.
- `Linker.nativeLinker()` throws `UnsupportedOperationException` instead of stopping the run.
- The beans tell of a pool for the heap and one for classes, and of six VM options, which Lucene reads.
- On `power` a compare-and-set takes no longer the more the threads have stored before.
- For each version's tag, CI makes wheels for Linux, macOS and Windows and one jar for all of them (`.github/workflows/packages.yml`), so that Rust isn't needed.
- A program's files get the same numbers on the emulated disk whatever computer runs it. They went by the order in which that computer lists a directory, which a program sees in `BasicFileAttributes.fileKey()`.

## 0.7.0-alpha.1, 27 December 2026

A new determino, written anew in Rust: an emulated machine that runs real Java programs a step at a time, driven from Python, from Java, or by hand in a debugger. It shares no code with 0.4, which runs your code inside a real JVM and searches through its orders. This one doesn't search yet.
