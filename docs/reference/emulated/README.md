# The emulated machine: reference

These pages describe what determino 0.7's emulated machine does, what it simplifies, and what it leaves out.

| Page | Covers |
|---|---|
| [jvm.md](jvm.md) | The JVM: start and end, class loading, threads, monitors, reflection, natives, JDK 21 and 25, limits |
| [openj9.md](openj9.md) | A machine whose JVM is OpenJ9 |
| [android.md](android.md) | A machine with Android's runtime and class library |
| [memory.md](memory.md) | Memory models: `plain`, `x86`, `s390x`, `views`, `arm`, `riscv`, and `power` with their variants |
| [compiler.md](compiler.md) | What HotSpot's C1 and C2 compilers do to loads and stores |
| [quirks.md](quirks.md) | Known faults of real JVMs and systems to switch off or on |
| [time.md](time.md) | Clocks, timed waits, and pace |
| [files.md](files.md) | Files, disks, power failures, mapped files, locks, and devices |
| [network.md](network.md) | Sockets, arrivals, resets, lost datagrams, and selectors |
| [host-passthrough.md](host-passthrough.md) | Host passthrough: a program that uses the host's files, network, clocks, and processes |
| [macos.md](macos.md) | A machine with a JDK for macOS |
| [windows.md](windows.md) | A machine with a JDK for Windows |

## Structure of a world

- A **world** is plain data: machines on a network, each with memory, a disk, a console, clocks, and an operating system with processes. A JVM is one kind of process. No JVM runs on the host.
- `world.possible_steps()` lists what can happen next, and `world.step(...)` performs a step. The world never chooses on its own.
- `world.copy()` creates an independent world. `world.state_equals(other)` compares two worlds. `world.save(path)` writes a world to disk, and `World.load(path)` reads it back with the same version of determino and the same build of the JDK, at the path it had or as `JAVA_HOME`. The file refers to the JDK by its path and a checksum. The operating system and processor can differ.
- `machine.look(component)` shows part of the state as text: `clock`, `threads`, `memory`, `locks`, `jvm`, `gone`, `disk`, `console`, or `net`. `threads` shows each frame with its method, source line, next instruction, locals, and operands.
- A snapshot holds the world, not what drives it. Replaying the same steps produces the same run. `world.run()` stays on one thread while it can proceed, so on a copy made mid-run it may take a different thread order than continuing the original run would have taken.
- Thread numbers, packet numbers, and addresses follow the order in which events happened. Two orders that reach the same state do not necessarily produce equal worlds.

## Operations that are not modelled

The run stops with `NotModelled`, which names what is missing. The program sees no exception, so it cannot continue with a wrong answer. A second kind of guest, a small assembler (`world.toy(...)`), runs on the same machines.

## Not modelled, or simpler

- The machine does not search: it takes the order that the script specifies.
- Each page ends with its own list.

In the code: `src/world.rs`, `crates/guest/src/guest/`, `src/drive/`.
