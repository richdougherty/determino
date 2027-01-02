# Find a bug in a library

To [steer a program to a fault](tests.md), you must know the fault: which thread stops where, and what the other threads do meanwhile. Use this page before that stage, when you have a library, a small program that uses it, and a suspicion. It maps each question to the call that answers it. Each call takes a handful of runs. None is a search: each tries one change at a time to a plain run, so a difference that it does not show can still exist.

## Which call for which question

| The question | The call |
|---|---|
| What does the program do in the library's own terms: each message handled, each connection returned? | [`world.trace(point, show=)`](tests.md#list-every-hit-of-a-point) |
| Stop when *this* message, key, or customer arrives | `world.run(until=point, when=lambda thread: ...)`, also with [`hold_at`](tests.md#hold-each-thread-at-a-point) |
| Does it matter if this step arrives late? | [`world.each_delayed_hit(point, outcome)`](tests.md#delay-each-hit-of-a-point) |
| Does it matter if this message is lost, or arrives twice? | [`world.each_skipped_call(method, outcome)`, `world.each_repeated_call(method, outcome)`](tests.md#skip-or-repeat-each-call-of-a-method) |
| Does it matter if this call fails once: a pool that refuses a task, a listener that throws? | [`world.each_thrown_exception(point, outcome, exception)`](tests.md#throw-an-exception-at-each-hit-of-a-point) |
| Which fields do two threads access without a common lock? | [`world.detect_races()`, then `world.races_report("org.example")`](tests.md#list-the-data-races-of-a-run) |
| Do two threads call an object at the same time that is meant for one? | [`world.detect_races(exclusive_calls="Ring.poll")`](tests.md#list-calls-that-only-one-thread-at-a-time-may-make) |
| Does the library ever call my listener from two threads at once? | [`exclusive_calls` with `each_delayed_hit`](tests.md#check-that-your-listener-is-never-called-by-two-threads-at-once) |
| Which updates can another thread's write undo, even though every access is locked or volatile? | [`world.lost_updates()`](tests.md#list-the-updates-that-can-be-lost) |
| What does this race do in its other orders? | [`world.try_race(race, outcome)`](tests.md#try-the-other-orders-of-a-race) |
| Why is this pair of accesses not a race? | [`world.happens_before(access, access)`](tests.md#find-out-what-orders-two-accesses) |
| Which threads read and write this field, and in what order? | [`world.access_log(field)`](tests.md#list-every-access-to-a-field) |
| Which field did a thread read too early on ARM, or from behind a store buffer? | [`world.stale_loads()`](memory-order.md#find-the-loads-that-were-stale) |
| Does one thread keep the others waiting? | [`world.timeline()`](tests.md#see-when-each-thread-ran) |
| Does each wait check its condition and its time limit again when the thread wakes too early? | [`world.each_spurious_wakeup(outcome)`](tests.md#wake-each-waiting-thread-for-no-reason) |
| Does it matter if this file call fails, or the power goes? | [`world.each_failed_syscall`](failures.md#fail-each-file-call-in-turn), [power cuts](power-cuts.md) |
| Does the program say that something is saved before it is? | [`world.unsynced_outputs()`](power-cuts.md#find-output-that-comes-too-early) |
| Does it matter if somebody sets the clock: a lease, a token, an id made of the time? | [`world.each_clock_shift`](failures.md#shift-the-clock-at-each-read-in-turn) |
| Does it matter if this answer is lost, or arrives in pieces? | [`server.each_dropped_reply`](played-server.md#drop-each-reply-in-turn), [`socket.each_split`](played-server.md#split-a-request-at-every-byte) |
| Does a thread wait for something that can never happen, such as a future nobody completes? | [`world.leaked_threads()`](tests.md#find-threads-that-nothing-can-wake) |
| Which threads wait for a notification that already came? | [`world.missed_notifications()`](tests.md#find-missed-notifications) |
| Can two locks deadlock, though this run did not? | [`world.lock_order_inversions()`](tests.md#find-lock-order-inversions) |
| Is each connection given back to the pool, and only once? | [`world.unpaired_calls(acquire, release)`](tests.md#find-calls-that-are-not-paired) |
| Which files or connections does the program never close? | [`world.leaked_files()`](tests.md#find-files-and-connections-that-are-never-closed) |
| Why does the run not end? | [What a run at its limit says](tests.md#find-out-why-a-run-does-not-end) |

A large program can take 15 seconds to start. [Start it once](tests.md#start-once-copy-often) and start each attempt from the saved world.

## Choose the point

Choose a point at the method that represents the library's concept: handling one message, putting a task into a queue, returning a connection to its pool, or writing to the journal. Calling `trace` with `show` then lists the run in those terms, and the numbers it prints are the ones `each_delayed_hit` uses.

**Delay the sender, not the receiver.** To test "this message comes late", choose the point where the sending thread is about to put the message into the queue. Holding a thread where it handles messages holds every later message in that queue too. Holding a thread inside a store or a pool only keeps that resource busy. Neither is the message arriving late.

**Bound the delay.** Without `seconds=`, the other threads run until they are idle while one thread is held. Every timer they wait for fires, and outcomes differ for trivial reasons. Set the length to a pause that could actually happen.

**Limit the runs with `when=`.** Select only the messages to one receiver, or only the sales to one customer.

## Read an empty list with care

- **Check the console first.** A program that ended early with an exception in `main`, for example because an argument is missing, also has no races.
- **Let both threads arrive before watching.** Two threads started one after the other are often ordered by unrelated synchronization: a lock taken while loading a class, class initialization, or a shared `println`. When that happens, no access of one thread is concurrent with the other's, and `races()` is empty even though the race exists. Run each thread to the call under test, hold it there, and call `detect_races()` only then.
- **Atomic state, wrong logic.** A flag that is given back after the last look at the work, or a check and an act that are each locked, will not appear in any list of races because every access is ordered. Hold the thread between the two steps instead, using `hold_at` or `each_delayed_hit`.

## Effect of the emulated clock on a test program

Time stands still while any thread can run, so two close calls to `System.nanoTime()` can return the same value. A program that names things by the clock will produce duplicate names, and a thread that runs until the clock moves on [never ends](tests.md#find-out-why-a-run-does-not-end). With `pace=1`, each step takes a nanosecond.

## Confirm it

A steered run shows that a schedule exists. Before reporting it, [test both the fault and its fix](tests.md#test-both-the-fault-and-its-fix), and run the same program on a real JVM, unsteered or with the delay built in, to observe the same outcome there.
