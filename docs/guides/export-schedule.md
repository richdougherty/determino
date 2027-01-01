# Export a schedule to a real JVM

Steer a program to a bug in determino, then export the thread order as Java that reproduces the bug without determino, for example for a bug report or a project's own tests.

```text
world = determino.World()
world.java("classes", "shop.Till")
schedule = determino.Schedule(world, "ann", "bob", main="shop.Till")
schedule.run_to("ann", "store Till.balance")
schedule.run_to_end("bob")
schedule.run_to_end("ann")
schedule.complete()
pathlib.Path("Replay.java").write_text(schedule.to_jdi(expected="balance 15\n"))
```

[`Schedule`](../reference/python.md#schedule) holds the threads named at the beginning until a step moves them. All other threads run freely. The steps:

- `run_to(thread, point)` runs the thread until it comes to the [point](../reference/points-and-steps.md#points), and holds it there.
- `run_to_end(thread)` runs a held thread to its end.
- `run_until_blocked(thread)` runs a held thread until it waits: for a lock, a notification, another thread, or the time. If another thread wakes it, it stays there until its next step.
- `release(thread)` lets a held thread run freely again.
- `wait_for(thread, point)` waits until a thread that is not held comes to the point, for example "until the second thread has the connection". The thread is not held.

With `run_to` and `release` on free threads, a schedule also covers a thread that a pool or a library starts in the middle of the run. It records where each step ends as a class, method, line and bytecode offset, and how many times the thread came there. On the real JVM, the steps happen in this order too: a thread that reaches its place early waits. Two methods write this record as Java. The [export-schedule example](../../examples/export-schedule) uses both on four small programs.

| | `to_latches(sources, expected)` | `to_jdi(expected, output_contains)` |
| --- | --- | --- |
| Writes | `TillOrder.java` (one `CountDownLatch` per stop), `TillOrder.patch` (the calls to add to the program) and `TillOrderTest.java` (JUnit) | `Replay.java`, one file that starts the program and steers it through the debugger interface (JDI) |
| Changes the program | one added call per place | no, it needs only the class files |
| Can stop a thread | before a line | before any bytecode, also in a library or the JDK |
| Use it for | a regression test | a bug report, or code that you can't change |

## Latches

`to_latches` returns the three files by name. Write them, and apply the patch in the source folder:

```text
patch -p1 -i TillOrder.patch
```

Add the two Java files, and run the test. Until the bug is fixed, the test fails with `every step of the order came about`. A program that hangs in this thread order fails the test after 10 seconds. A fix often makes the thread order impossible: with `synchronized`, Bob can't run while Ann holds the lock. Therefore, a thread waits at most 5 seconds for a step (`-Dorder.seconds=5`). Then all threads run freely, and the test prints which step did not come about. If you see this message without having fixed anything, the schedule no longer fits the program, and passing means nothing.

`to_latches` raises `NotExportable`, with the reason, where a latch before a line can't create the same thread order. This often happens when a thread's first line takes a lock, or when a waiting thread is woken but must not go on yet. In `count++`, the load and the store are on one line, so no statement fits between them: split the line, or use breakpoints.

## Breakpoints (JDI)

```text
java Replay.java CLASSPATH
```

If the console also shows the time of day or other noise, pass the text that shows the bug: `schedule.to_jdi(output_contains="balance 10")`. The exit status is 0 if the program printed the same output as in determino, 1 if it printed something else, and 2 if a step was not reached within 10 seconds (`-Dreplay.seconds=10`). If the program hung in determino, for example in a deadlock, it must hang here too: `Replay` stops it after that time, prints `it did not end`, and exits with 0. `Replay.java` needs a JDK with the module `jdk.jdi`, which a full JDK has and a plain Java runtime does not. It depends on the exact class files because it stops at bytecode offsets. Export it again after recompiling changed source or, if a stop is in the JDK, for another JDK.

## Limits

- Only thread order is exported. Effects of the memory model (a store that another thread sees late), power cuts, network faults and the clock have no counterpart in latches or breakpoints. Latches also make earlier stores visible to the waiting thread, so they can hide a missing `volatile`.
- Each step must be possible while the held threads stand still. A thread is found by its name, so each thread in the schedule needs a unique name.
- A debugger can't stop a thread inside a native method, or between the call of a `synchronized` method and its lock. The schedule then holds the thread right before the call, for example before the swap within `AtomicInteger.incrementAndGet`. If the thread has already touched shared memory in the call, `run_to` raises `NotExportable`.
- Free threads run in any order between the steps, and all threads run freely after the last step. If the result depends on their thread order, hold them and `run_to_end` them one by one.

To repeat a debugger session in determino itself, use [`export-test`](debugger.md#turn-a-session-into-a-test).
