# Export a schedule to a real JVM

Steer a program to a bug in determino, then write the thread order as Java that reproduces the bug without determino, for example for a bug report or for a project's own tests.

```text
python3 examples/export-schedule/run.py out
```

[run.py](run.py) steers four small programs and writes the files for each to a folder in `out`:

```text
schedule = Schedule(world, "ann", "bob", main="shop.Till")
schedule.go("ann", "store Till.balance")
schedule.finish("bob")
schedule.finish("ann")
schedule.done()
```

`Schedule` ([schedule.py](schedule.py)) holds the threads named at the beginning until a step moves them. All other threads run freely. The steps:

- `go(thread, point)` runs until the thread comes to the [point](../../docs/reference/points-and-steps.md#points), and holds it there.
- `finish(thread)` runs a held thread to its end.
- `waits(thread)` runs a held thread until it waits: for a lock, a notification, another thread, or the time. If another thread wakes it, it stays there until its next step.
- `release(thread)` lets a held thread run freely again.
- `passes(thread, point)` waits until a thread that is not held comes to the point, for example "until the second thread has the connection". The thread is not held.

With `go` and `release` on free threads, a schedule also covers a thread that a pool or a library starts in the middle of the run. It records where each step ends as a class, method, line and bytecode offset, and how many times the thread came there. The steps happen in this order on the real JVM too: a thread that reaches its place early waits. Two writers use this record:

| | [latches.py](latches.py) | [breakpoints.py](breakpoints.py) |
| --- | --- | --- |
| Writes | `TillOrder.java` (one `CountDownLatch` per stop), `TillOrder.patch` (the calls to add to the program) and `TillOrderTest.java` (JUnit) | `Replay.java`, one file that starts the program and steers it through the debugger interface (JDI) |
| Changes the program | one added call per place | no, it needs only the class files |
| Can stop a thread | before a line | before any bytecode, also in a library or the JDK |
| Use it for | a regression test | a bug report, or code that you can't change |

## Latches

```text
patch -p1 -i TillOrder.patch
```

Apply the patch in the source folder, add the two Java files, and run the test. It fails, with `every step of the order came about`, until the bug is fixed. A program that hangs in this order fails the test after 10 seconds. A fix often makes the order impossible: with `synchronized`, Bob can't run while Ann holds the lock. A thread therefore waits at most 5 seconds for a step (`-Dorder.seconds=5`). Then all threads go on freely, and the test prints which step did not come about. If you see this message without having fixed anything, the order no longer fits the program, and passing means nothing.

`latches.py` raises `NotWritable`, with the reason, where a latch before a line can't create the same order. This is often the case when a thread's first line takes a lock, or when a waiting thread is woken but must not go on yet. In `count++` the load and the store are on one line, so no statement fits between them: split the line, or use breakpoints.

## Breakpoints

```text
java Replay.java CLASSPATH
```

If the console also shows the time of day or other noise, pass the text that shows the bug: `breakpoints.write(schedule, shows="balance 10")`. The exit status is 0 if the program printed the same as in determino, 1 if it printed something else, and 2 if a step was not reached within 10 seconds (`-Dreplay.seconds=10`). If the program hung in determino, for example in a deadlock, it must hang here too: `Replay` stops it after that time, prints `it did not end`, and exits with 0. `Replay.java` needs a JDK with the module `jdk.jdi`, which a full JDK has and a plain Java runtime does not. It depends on the exact class files, because it stops at bytecode offsets. Export it again after recompiling changed source or, if a stop is in the JDK, for another JDK.

## Limits

- Only thread order is exported. Effects of the memory model (a store that another thread sees late), power cuts, network faults and the clock have no counterpart in latches or breakpoints. Latches also make earlier stores visible to the waiting thread, so they can hide a missing `volatile`.
- Each step must be possible while the held threads stand still. A thread is found by its name, so each thread in the schedule needs a name of its own.
- A debugger can't stop a thread inside a native method, or between the call of a `synchronized` method and its lock. The schedule then holds the thread right before the call, for example before the swap within `AtomicInteger.incrementAndGet`. If the thread has already touched shared memory in the call, `go` raises `NotWritable`.
- Free threads run in any order between the steps, and all threads do after the last step. If the result depends on their order, hold them and `finish` them one by one.

To repeat a debugger session in determino itself, use [`export-test`](../../docs/guides/debugger.md#turn-a-session-into-a-test).
