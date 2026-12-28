# The emulated machine: reference

These pages say what determino 0.7's emulated machine does, what it simplifies and what it leaves out.

| Page | Covers |
|---|---|
| [jvm.md](jvm.md) | The JVM: start and end, class loading, threads, monitors, reflection, natives, JDK 21 and 25, limits |
| [openj9.md](openj9.md) | A machine whose JVM is OpenJ9 |
| [memory.md](memory.md) | Memory models: `plain`, `x86`, `views`, `arm` and `power` with their variants |
| [compiler.md](compiler.md) | What HotSpot's compilers C1 and C2 do to loads and stores |
| [quirks.md](quirks.md) | Known faults of real JVMs and systems, to switch off or on |
| [time.md](time.md) | Clocks, timed waits and pace |
| [files.md](files.md) | Files, disks, power failures, mapped files, locks and devices |
| [network.md](network.md) | Sockets, arrivals, resets, lost datagrams and selectors |
| [real-world.md](real-world.md) | A program with this computer's own files, network, clocks and processes |
| [macos.md](macos.md) | A machine with a JDK for macOS |
| [windows.md](windows.md) | A machine with a JDK for Windows |

## How the machine is put together

- A **world** is plain data: machines on a network, each with memory, a disk, a console, clocks and an operating
  system with processes. A JVM is one kind of process. No JVM of the computer runs.
- `world.can()` lists what can happen next; `world.step(...)` does it. The world never chooses by itself.
- `world.copy()` gives a world that goes its own way. `world.same_as(other)` compares two. `world.save(path)` writes
  one down and `World.load(path)` reads it back, with the same version of determino and the same JDK there. The JDK
  image is written as its path and a check.
- `machine.look(component)` shows a part of the state as text: `clock`, `threads`, `memory`, `locks`, `jvm`, `gone`,
  `disk`, `console` or `net`. `threads` shows each frame with its method, source line, next instruction, locals and
  operands.
- A snapshot holds the world and not whoever drives it. The same steps make the same run again. `world.run()` keeps
  to one thread while it can go on, so from a copy made in the middle of a run it may take another order than it
  would have gone on in.
- Thread numbers, packet numbers and addresses follow the order in which things happened. So two orders that come to
  the same place need not give equal worlds.

## When something is not modelled

The run stops with `NotModelled`, which names what is missing. The program sees no exception, so it cannot go on with
a wrong answer. A second guest kind, a small assembler (`world.toy(...)`), runs on the same machines.

## Not modelled, or simpler

- The machine searches for nothing: it takes the order that the script says.
- Each page ends with its own list.

In the code: `src/world.rs`, `src/guest.rs`, `src/drive.rs`, `src/script.rs`, `src/toy.rs`.
