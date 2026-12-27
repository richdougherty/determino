# Changes

## 0.7.1-alpha.1, not yet released

- A program's files get the same numbers on the emulated disk whatever computer runs it. They went by the order in which that computer lists a directory, which a program sees in `BasicFileAttributes.fileKey()`.

## 0.7.0-alpha.1, 27 December 2026

A new determino, written anew in Rust: an emulated machine that runs real Java programs a step at a time, driven from Python, from Java, or by hand in a debugger. It shares no code with 0.4, which runs your code inside a real JVM and searches through its orders. This one doesn't search yet.
