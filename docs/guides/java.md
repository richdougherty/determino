# Write tests in Java

Use the Java library to write tests for Java programs on the emulated machine. It has most features of the Python library. Your test runs on your own JVM (version 17 or later). The program under test runs from its class files on the emulated machine.

## Write a test

Load the program under test from a directory of class files, such as `target/classes`, and control its threads inside a `World`:

```java
import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.world.*;
import org.junit.jupiter.api.Test;

class TillTest {
    @Test
    void twoCanPayAtOnce() {
        try (World world = new World()) {
            Machine jvm = world.java("target/classes", "Till").start();
            EmulatedThread ann = jvm.begin("Ann").until(Point.line("Till.pay", 6));
            world.run().hold(ann).go();
            assertEquals(20L, jvm.staticField("Till.balance"));
            world.run().go();
            assertEquals("left: -60", jvm.console().strip());
        }
    }
}
```

You can also place the program inside the test as its own class with a `main` method. It then has the test's class path, including libraries:

```java
class TillTest {
    static class Till {
        static long balance = 100;

        static void pay(long sum) {
            if (balance >= sum) {
                balance -= sum;
            }
        }

        public static void main(String[] args) throws Exception {
            Thread ann = new Thread(() -> pay(80), "Ann");
            Thread bob = new Thread(() -> pay(80), "Bob");
            ann.start();
            bob.start();
            ann.join();
            bob.join();
            System.out.println("left: " + balance);
        }
    }

    @Test
    void oneCanOverwriteWhatTheOtherPaid() {
        try (World world = new World()) {
            Machine jvm = world.java(Till.class).start();
            EmulatedThread ann = jvm.begin("Ann").until(Point.store("TillTest$Till.balance"));
            world.run().hold(ann).go();
            world.run().go();
            assertEquals("left: 20", jvm.console().strip());
        }
    }
}
```

The program does not see fields held by the test. It runs from the class files on another machine.

## Try every fault in turn

`world.eachFailedSyscall(outcome, error)` runs a copy of the world once for each system call that changes a file, making that single call return the error. `outcome` is a function that runs the world and returns what your test checks. The result is a `FaultSweep`. Its `different()` method lists the runs whose outcome differs from the run without a fault, and `toString()` describes them.

```java
try (World world = new World()) {
    world.java("classes", "Report").start();
    FaultSweep<String> sweep = world.eachFailedSyscall(w -> {
        w.run().go();
        return w.machines().get(0).console();
    }, "ENOSPC");
    assertTrue(sweep.different().stream().noneMatch(r -> "saved\n".equals(r.outcome())), sweep.toString());
}
```

A failing assertion inside the function also counts as a different outcome, and `FaultRun.error()` returns it. Two more methods work the same way:

- `world.eachShortIo(outcome)` lets one read or write at a time transfer only one byte.
- `machine.eachPowerCut(directory, outcome)` cuts the power before each system call that changes a file in the directory, and at the end. It then runs the program again with each set of files that the disk can have kept.

[Trigger failures](failures.md#fail-each-file-call-in-turn) and [Test power cuts](power-cuts.md#cut-the-power-before-each-file-call) explain all three.

## Delay each hit of a point

`world.eachDelayedHit(point, outcome)` runs a copy of the world once for each time that a thread reaches the point. In that run, the thread is held there until the other threads are idle:

```java
DelayedHits<String> hits = world.eachDelayedHit(Point.method("Shop.record"), w -> {
    w.run().go();
    return w.machines().get(0).console();
});
assertEquals(List.of(), hits.different(), hits.toString());
```

`world.trace(point, show)` lists the same hits, with the thread, the line, and what `show` returns. `world.run().until(point).when(condition)` stops only where the condition returns true for the thread. [Delay each hit of a point](tests.md#delay-each-hit-of-a-point) explains which point to choose.

## Start a slow program only once

A server can take a minute to start. `World.cached` starts it once and keeps the world in a file for subsequent test runs:

```java
World world = World.cached("queue", () -> {
    World made = new World();
    made.java("target/classes", "Queue").start();
    made.run().until(Point.outputs("ready")).go().at();
    return made;
});
```

The function runs again when determino, the JDK, the class files, the test's own class, or the name change. Pass anything else it uses, such as an external variable, as a further argument. The files are in your cache directory, or in `DETERMINO_CACHE`; [cached worlds in Python](tests.md#start-once-copy-often) follow the same rules.

A file does not hold your test's code, so add a [played server](played-server.md) or a native library to the world that `World.cached` returns.

## Get the library

Download `determino.jar` from the [releases page](https://github.com/richdougherty/determino/releases). It contains the native libraries of all systems. Add it to your test's class path.

To build the library and run its tests instead, you need Rust and a JDK. Run:

```sh
make java PROFILE=release
```

This produces `java/target/determino.jar`, which contains the native library for this platform.

JDK 24 and later print a warning unless started with `--enable-native-access=ALL-UNNAMED`.

To use the library from Maven or Gradle, copy it into a directory laid out as a Maven repository:

```sh
sh java/maven.sh ~/determino-repository
```

Add that directory as a repository, `file:///path/to/determino-repository`, and depend on `nz.rd.determino:determino` with the version from `Cargo.toml`. [java/example](../../java/example) is a small Maven project that does this.

## From Python to Java

The table below maps Python calls to their Java equivalents:

| Python | Java |
|---|---|
| `world.java("classes", "Main", memory="x86")` | `world.java("classes", "Main").memory("x86").start()` |
| `thread.until("Main.run:9")` | `thread.until(Point.line("Main.run", 9))` |
| `thread.until("store Main.done")` | `thread.until(Point.store("Main.done"))` |
| `jvm.begin("worker")`, `jvm.begin_all("a", "b")` | `jvm.begin("worker")`, `jvm.beginAll("a", "b")` |
| `determino.Replayed(world, 7000, "session.json", determino.lines)` | `world.server(7000).replay(Recording.read(Path.of("session.json"), Recording::lines))` |
| `world.run(hold=[a], until=p)` | `world.run().hold(a).until(p).go()` |
| `world.run(hold=["disk"])`, also `"network"`, `"time"` | `world.run().holdDisk().go()`, `holdNetwork()`, `holdTime()` |
| `jvm.static_field("Main.count")` | `jvm.staticField("Main.count")` |
| `jvm.compile("Main.run", place=1)` | `jvm.compile("Main.run", "place=1")` |
| `jvm.java("Other", arguments=["a"])`, `process.kill()` | `jvm.java("Other").arguments("a").start()`, `process.kill()` |
| `client = world.connect_client(7000)`, `client.request(b"PIN 1\n")`, `client.ended` | `client = world.connectClient(7000)`, `client.request("PIN 1\n")`, `client.ended()` |
| `server = determino.Server(world, 7000)`, `server.on_data = lambda c, data: c.send(b"OK\n")` | `server = world.server(7000).onData((c, data) -> c.send("OK\n"))` |
| `c.holding = True`, `c.release()`, `c.log` | `c.hold(true)`, `c.release()`, `c.log()` |
| `server.each_dropped_reply(outcome, close=True)` | `server.eachDroppedReply(outcome, true, reply -> true)` |
| `client.socket.each_split(data, outcome)`, with `truncate=True` | `client.eachSplit(data, outcome)`, `client.eachTruncation(data, outcome)` |
| `c.unread`, then `c.unread = c.unread[4:]` | `c.unread()`, then `c.consume(4)` |
| `client.on(copy)`, `client.each_exchange([b"a\n", b"b\n"], depth=2)` | `client.on(copy)`, `client.eachExchange(List.of("a\n", "b\n"), 2)`: an `Exchanges` |
| `p = jvm.scripted_process("backup")`, `f = p.open("/tmp/x", "w")` | `p = jvm.scriptedProcess("backup")`, `f = p.act(Act.open("/tmp/x", "w"))` |
| `w = p.watcher()`, `w.watch(f)`, `p.wait_on(w)`, `world.attach(p, act)` | `w = p.watcher()`, `p.act(Act.watch(w, f))`, `p.waitOn(w)`, `world.attach(p, act)` |
| `f.lock(now=False)`, later `p.answer()` | `p.leave(lock)` with `lock = Act.lock(f, 0, 1, false)`, later `p.answer(lock)` |
| `jvm.virtual_threads` | `jvm.virtualThreads()` |
| `world.copy()` | `world.copy()`; close each |
| `world.run(hold=["pool-*"])` | `world.run().hold("pool-*").go()`; a name without `*`, `?`, or `[...]` that no live thread has throws `IllegalArgumentException`, which lists the names |
| `world.run(hold_at=p)`, `ended.held` | `world.run().holdAt(p).go()`, `ended.held()` |
| `world.run(until=p, next_hit=True)` | `world.run().until(p).nextHit().go()` |
| `ended.steps_by_thread`, `ended.seconds`, `repr(ended)` | `ended.stepsByThread()`, `ended.time()` or `ended.seconds()`, `ended.toString()` |
| `world.advance_time(20)`, `world.advance_time(20, hold=[a])` | `world.advanceTime(Duration.ofSeconds(20))`, `world.run().hold(a).advanceTime(Duration.ofSeconds(20))` |
| `world.advance_time(60, drift={a: 100})` | `world.run().drift(a, 100).advanceTime(Duration.ofSeconds(60))` |
| `world.pending_events()`, `world.advance_to_next_event()` | `world.pendingEvents()`, `world.advanceToNextEvent()` (returns an `Optional`) |
| `a.set_wall_clock("2028-02-29T23:59:50Z")` | `a.setWallClock(Instant.parse("2028-02-29T23:59:50Z"))` |
| `NativeLibrary(jvm, "store", {"Store.open": f}, functions={"size": g})` | `jvm.nativeLibrary("store").method("Store.open", f).function("size", g)`; the functions take a [`NativeCall`](native-libraries.md#write-the-library-in-java) |
| `world.where()`, `thread.on_stack("Till.pay:15")` | `world.where()`, `thread.on_stack("Till.pay:15")` |
| `thread.until("returns Till.pay")` | `thread.until(Point.returns("Till.pay"))` |
| `thread.until("ArrayList.add from Till.pay")` | `thread.until(Point.method("ArrayList.add", "Till.pay"))` |
| `world.run(until="throws")`, `"throws IllegalStateException"` | `world.run().until(Point.throwsException()).go()`, `Point.throwsException("IllegalStateException")` |
| `world.run(until="changes file /data/")` | `world.run().until(Point.changesFile("/data/")).go()` |
| `world.run(until=determino.frees_memory(at))` | `world.run().until(Point.freesMemory(at)).go()` |
| `world.run(until="reads socket")`, `"writes socket 7000"` | `world.run().until(Point.readsSocket()).go()`, `Point.writesSocket(7000)` |
| `world.observe()`, `world.traffic()`, `world.traffic(7000)` | `world.observe(true)`, `world.traffic()`, `world.traffic(7000)`: a list of `Traffic` records |
| `world.each_failed_syscall(outcome, "EIO")`, `world.each_short_io(outcome)` | `world.eachFailedSyscall(outcome, "EIO")`, `world.eachShortIo(outcome)`: a `FaultSweep` |
| `jvm.each_power_cut("/data", outcome)` | `jvm.eachPowerCut("/data", outcome)`: a `FaultSweep` |
| `world.each_altered_hit("Till.pay", change, outcome)` | `world.eachAlteredHit(Point.method("Till.pay"), change, outcome)`: an `AlteredHits` |
| `world.each_skipped_call("Mailbox.offer", outcome, return_value=True)` | `world.eachAlteredHit(Point.method("Mailbox.offer"), t -> t.forceReturn(true), outcome)` |
| `world.each_repeated_call("Orders.receive", outcome)` | `world.eachAlteredHit(Point.method("Orders.receive"), t -> t.repeatCall(), outcome)` |
| `world.each_thrown_exception("Pool.execute", outcome, "java.lang.IllegalStateException", "full")` | `world.eachAlteredHit(Point.method("Pool.execute"), t -> t.throwException("java.lang.IllegalStateException", "full"), outcome)` |
| `world.each_spurious_wakeup(outcome, package="org.example")` | `world.eachSpuriousWakeup(outcome, "org.example", 100)`, or without the last two: an `AlteredHits` |
| `late = thread.detach_call(True)` | `late = thread.detachCall(true)` |
| `world.each_clock_shift(-3600, outcome)` | `world.eachClockShift(Duration.ofHours(-1), outcome)`: an `AlteredHits` |
| `thread.step_io(5)`, `thread.pending_stores`, `thread.file_syscall` | `thread.stepIo(5)`, `thread.pendingStores()`, `thread.fileSyscall()`: an `Optional` with a `Syscall` |
| `machine.clock`, `machine.disk_latency`, `machine.flush_stores()` | `machine.clock()`: a `ClockState`, `machine.diskLatency()`, `machine.flushStores()` |
| `world.network_summary()` | `world.networkSummary()`: a `NetworkSummary` |
| `with world.profile() as p: world.run()` | `Profile p = world.profile(() -> world.run().go())` |
| `jvm.views("Box.ready")`, `jvm.pending_views()`, `jvm.pending_views(100, include_jdk=False)` | `jvm.views("Box.ready")`, `jvm.pendingViews()`, `jvm.pendingViews(100, false)`: `Views` records |
| `world.history_profile()` | `world.historyProfile()` |
| `print(world.timeline())` | `System.out.println(world.timeline())`; `timeline().threads()` has the states of each thread |
| `world.access_log("Till.balance")` | `world.accessLog("Till.balance")`: a list of `LoggedAccess` records |
| `world.unpaired_calls(acquire, release)` | `world.unpairedCalls(acquire, release)`: a list of `UnpairedCall` records |
| `world.unsynced_outputs()` | `world.unsyncedOutputs()`: a list of `UnsyncedOutput` records |
| `world.missed_notifications()` | `world.missedNotifications()`: a list of `MissedNotification` records. `world.allMissedNotifications()` also lists threads that wait inside the JDK |
| `world.lock_order_inversions()` | `world.lockOrderInversions()`: a list of `LockOrderInversion` records. `world.guardedLockOrderInversions()` lists those under a common lock |
| `world.leaked_files()` | `world.leakedFiles()`: a list of `LeakedFile` records. `world.openFiles()` also lists what the program can still close and what the JDK opened |
| `world.stale_loads()` | `world.staleLoads()`: a list of `StaleLoad` records |
| `world.detect_races()`, `world.races()`, `world.races_report()` | `world.detectRaces(true)`, `world.races()`: a list of `Race` records, `world.racesReport()` |
| `world.monitors()` | `world.monitors()`: a list of `MonitorState` records |
| `world.inject_datagram(b"x", ("10.0.0.2", 5000), (machine.address, 7000))` | `world.injectDatagram(bytes, "10.0.0.2:5000", machine.address() + ":7000")` |
| `world.detect_races(package="org.example", include_potential=True, exclusive_calls="Ring.poll")`, `world.potential_races()` | `world.detectRaces(new RaceOptions().packages("org.example").includePotential().exclusiveCalls("Ring.poll"))`, `world.potentialRaces()` |
| `world.try_race(race, outcome)` | `world.tryRace(race, outcome)`, for a `Race` or a `LostUpdate`: a `TriedRace` of `TriedOrder`. Call `recordHistory(true)` before the run that finds the race |
| `world.happens_before(first, second)` | `world.happensBefore(first, second)`: an `Optional<HappensBefore>` |
| `world.lost_updates()` | `world.lostUpdates()`: a list of `LostUpdate` records |
| `world.leaked_threads()` | `world.leakedThreads()`: a list of threads |
| `world.history = True`, `world.reverse_continue("store Main.done")` | `world.recordHistory(true)`, `world.reverseContinue(Point.store("Main.done"))`: an `Optional` with the thread |
| `thread.next_line()`, `thread.next_line(into=True)`, `thread.step_out()` | `thread.nextLine()`, `thread.stepInto()`, `thread.stepOut()` |
| `world.run_to(p, hold=[a])` | `world.run().hold(a).until(p).go()`, then check `ended.thread()` |
| `a.accesses("returns Till.pay").conflicts_with(b.accesses("returns Till.pay"))` | `a.accesses(Point.returns("Till.pay")).conflictsWith(b.accesses(Point.returns("Till.pay")))`: a list of `Conflict` records |

A run that reaches its step limit says where its steps went. `ended.toString()` is then a line such as `limit after 20000 steps: 99% sweeper; 5970 s of the world's time`. Here, a thread named `sweeper` took nearly all the steps while the world's time advanced by 5970 seconds, so a timer kept the run alive. `world.where()` returns one line for each live thread with its state and its innermost calls outside the JDK.

See the Javadoc for the rest of the API. It also includes `afterPowerCuts`, a list of what a power cut could leave.
