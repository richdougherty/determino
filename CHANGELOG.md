# Changes

## 0.7.1-alpha.1, 27 December 2026

- Machines of 32 bits, x86 and ARM, with a JDK for Linux: `bits=32`, or a JDK for 32-bit x86. A plain `long` goes in two halves there. `armv7` is an ARM processor where a store can reach one thread before another.
- A JDK whose vendor gives more properties than others at its start (BellSoft's Liberica) runs, too. It ended in an `ArrayIndexOutOfBoundsException` before.
- `machine.compile_quickly(method)`: what HotSpot's quick compiler C1 makes of a method. A thread can then find its own old value after a volatile load that shows a newer one ([JDK-8391181](https://bugs.openjdk.org/browse/JDK-8391181)).
- Symbolic links, on Linux and macOS.
- `Linker.nativeLinker()` throws `UnsupportedOperationException` instead of stopping the run.
- The beans tell of a pool for the heap and one for classes, and of six VM options, which Lucene reads.
- On JDK 21 a `notify` can be lost to an interrupt of the same moment, as in HotSpot, if a script asks for it (`overlook`).
- On Linux a listener's close can be done in two steps (`shut`): a client that connects in between can read a plain end before the reset.
- On Windows `parkUntil` with a time that is over leaves the thread's permit, as there.
- On `power` a compare-and-set takes no longer the more the threads have stored before.
- determino itself runs on Windows too. The tests that pass on Linux and macOS pass there.
- In the debugger a backslash is one, so that paths on Windows can be typed.
- For each version's tag, CI makes wheels for Linux, macOS and Windows and one jar for all of them (`.github/workflows/packages.yml`), so that Rust isn't needed.
- A program's files get the same numbers on the emulated disk whatever computer runs it. They went by the order in which that computer lists a directory, which a program sees in `BasicFileAttributes.fileKey()`.

## 0.7.0-alpha.1, 27 December 2026

A new determino, written anew in Rust: an emulated machine that runs real Java programs a step at a time, driven from Python, from Java, or by hand in a debugger. It shares no code with 0.4, which runs your code inside a real JVM and searches through its orders. This one doesn't search yet.
