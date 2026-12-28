# Faults in the JDK's own classes

Each directory has a small program, a script that takes it to a fault in `java.util.concurrent`, and what that prints. All are run with every test of this repository, on JDK 21. The faults are in the emulated machine's run of the JDK's unchanged class files; each script says in its first lines what goes wrong and where.

| | What goes wrong |
|---|---|
| [await-false-timeout](await-false-timeout) | after an `OutOfMemoryError`, `Condition.await` with a time says too early that it is over |
| [fork-again](fork-again) | a fork/join pool stops when a task is forked again |
| [map-resize-stuck](map-resize-stuck) | after an `OutOfMemoryError`, a `ConcurrentHashMap` never grows again |
| [map-size-wrong](map-size-wrong) | after an `OutOfMemoryError`, the size of a `ConcurrentHashMap` is wrong for good |
| [skip-list-size-wrong](skip-list-size-wrong) | the same of a `ConcurrentSkipListMap` |

Run one with `python3 examples/jdk-faults/map-size-wrong/run.py`. They also show how to write such a script.
