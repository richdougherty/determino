# Memory models

When two threads share a plain field, a read may return an old value, and two writes may seem to happen in the wrong order. How far that goes depends on the CPU, the JIT compiler and the Java specification. A _memory model_ is a precise statement of it, and _determino_ runs your test under one.

If every shared field is `volatile`, `final` or guarded by a lock, you can skip this page.

## Which one?

| Your question | Set | |
|---|---|---|
| Does it work on x86-64 servers? | nothing | the default: `X86_64`, with the JIT compiler |
| Does it work on ARM servers and Apple silicon? | `memoryModel = MemoryModel.ARM64` | the CPU, with the JIT compiler |
| Is it right by the Java specification, on any JVM? | `memoryModel = MemoryModel.JMM` | wider than any one machine |
| Is it wrong even if nothing is reordered? | `memoryModel = MemoryModel.SEQUENTIAL` | every read sees the latest write |

The default is `X86_64` on every computer, an ARM one too: a test then gives the same result for everyone who runs it.

If your code is lock-free, test it under `ARM64` as well, wherever it will run. Most of what goes wrong on ARM is wrong by the specification too, and x86-64 hides it.

There is also `ARM32`, for 32-bit ARM, and `POWER`, which is experimental.

## An example: the wrong volatile

One thread writes a value and then sets a flag. The other looks at the flag and, if it is set, reads the value. Somebody knew that a `volatile` was needed, and put it on the wrong field:

<!-- doc:name wrong-volatile -->
```java
package com.example;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.MemoryModel;
import nz.rd.determino.junit.DeterminoTest;

class HandoverTest {
    volatile int data;
    boolean ready;

    @DeterminoTest(explore = 2, memoryModel = MemoryModel.SEQUENTIAL)
    void theFlagMeansTheDataIsThere() throws InterruptedException {
        Thread writer = new Thread(() -> {
            data = 42;
            ready = true;
        });
        writer.start();
        if (ready) {
            assertEquals(42, data);
        }
        writer.join();
    }
}
```

Under `SEQUENTIAL`, where threads only take turns, this passes. Take the memory model out, so that the test runs under the default, and it fails: `expected: <42> but was: <0>`.

Here is the same test with `volatile` in each place:

| `volatile` on | `SEQUENTIAL` | `X86_64` | `ARM64` | `JMM` |
|---|---|---|---|---|
| neither | passes | fails | fails | fails |
| `data` | passes | fails | fails | fails |
| `ready` | passes | passes | passes | passes |

An x86-64 CPU would never reorder these accesses. The JIT compiler does: it may read `data` before it reads `ready`, even where `data` is the volatile one. The schedule says so:

```text
main: the compiler's place for the read of HandoverTest@t#1.data: scheduled earlier, 0 (usually: the latest, 42)
```

You may never see it on your own machine, as it takes a compiler that picks that order and a writer that comes in between. An ARM CPU adds a second way: it may make the plain write to `ready` visible before the volatile write to `data`.

Only the last row is right. A write to a volatile field publishes what the thread wrote before it, and a thread that reads that value sees it all. So the `volatile` goes on the field that you write last and read first.

## What each model allows

Memory models are compared by tiny programs called litmus tests. Here `x` and `y` start at 0, and each program has an outcome that would be impossible if the threads simply took turns. "Yes" means that the model allows it:

| Program | Outcome | `SEQUENTIAL` | `X86_64` | `ARM64` | `JMM` |
|---|---|---|---|---|---|
| **Store buffering.** Each thread writes one field, then reads the other. | both read 0 | no | yes | yes | yes |
| The same, with volatile fields | both read 0 | no | no | no | no |
| **Message passing.** One writes `x`, then `y`. The other reads `y`, then `x`. | new `y`, old `x` | no | yes | yes | yes |
| The same, with `y` volatile | new `y`, old `x` | no | no | no | no |
| **Load buffering.** Each thread reads one field, then writes the other. | both read what the other wrote | no | yes | yes | yes |
| **Independent reads.** Two threads write one field each. Two more read both, in opposite orders. | they disagree on which came first | no | yes | yes | yes |
| The same, with volatile fields | they disagree on which came first | no | no | no | no |

The columns look alike because the JIT compiler is in all but the first. For the CPU alone, use `edition = "2026-12-minimal"`. Then x86-64 allows only the first program, store buffering.

This version finds load buffering only between fields that the threads read and write directly, as in `s.x = 1`, and only when each thread stores what it read in a field. It misses the outcome if the threads share array elements, or reach the fields through a `VarHandle`, `Unsafe` or an atomic's plain methods. It also misses it if your test puts the result in an array, as in `r[0] = y`, or prints it.

One order is kept in every column. If a thread needs the result of one read to know where to read next, the second read doesn't go first. That holds for an object's field after the reference to the object, and for an array's element after its index. An index is followed only within one method. If it goes through a call or a box between the read and the array access, a run can show an element older than its index, which no processor allows. To avoid that false alarm, make the index `volatile`, or read the index and the element in the same method. Under `JMM` it is the default edition that keeps it, as the specification doesn't ask for it, and with load buffering a thread may still read an index before another thread has written it.

## Editions

An _edition_ says how much of all this is on. It is a table of defaults with a date, and it never changes:

| Edition | What it is | Its model |
|---|---|---|
| `2026-12-minimal` | the bare model: no compiler, no surprises | `SEQUENTIAL` |
| `2026-12-typical` | what real JVMs do | `X86_64` |
| `2026-12-maximal` | everything there is, and slow | `ARM32` |
| `latest` | the newest typical one, and the default | `X86_64` |

If you name none, _determino_ uses `latest` and prints a line that says so. Name one, on the test class or for the whole build with `-Ddetermino.edition=2026-12-typical`, and an update won't change your results.

Each part of an edition can be turned on or off by name, as in `without = "loadBuffering"`, and for some classes only, as in `without = "compilerReorderings(com.example.lib.**)"`. The [reference](reference.md#options-by-name) lists the ones you may want.

## What no model covers

- A read may return a value that is written later only if that value is a constant in the program.
- A read goes back over the 32 latest writes to a place, and no further.
- A `long` or `double` is read in halves, as on a 32-bit JVM, only with `wordTearing`.
- 32-bit x86 isn't modelled.

So a pass under `JMM` is strong evidence that code is right by the specification, and not a proof. [How it works](internals.md#what-a-read-may-return) says what each model is built from, and where it is stricter than the real thing.
