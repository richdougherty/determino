# Write a test

This page shows how to write determino tests that steer threads in your program, assert results, and speed up slow runs. A determino test runs the program to a point and checks what must be true there or afterwards. It fails the same way each time, or does not fail.

## Say where a thread is to stop

Create a `World`, load the program, begin a thread, and call `until` to set where it stops:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Queue")
taker = jvm.begin("taker")
taker.until("Queue.take:9")
```

`until` accepts any of these targets (see [Points and steps](../reference/points-and-steps.md) for the full list):

- A method: `"Queue.take"`
- A line: `"Queue.take:9"`
- An instruction: `"Queue.take@16"`
- A step on a field: `"store Queue.items"` (a field name survives source changes better than a line number does)
- Object creation: `"new Node"`
- A return from a method: `"returns Queue.take"`, with the returned value as `thread.calls[0].operands[-1]`
- A method when a certain method calls it: `"ArrayDeque.poll from Queue.take"`
- A `throw` of an exception: `"throws IllegalStateException"`

Here is the `Queue` program:

```java
import java.util.ArrayDeque;

public class Queue {
    static final ArrayDeque<String> items = new ArrayDeque<>();

    static String take() throws InterruptedException {
        synchronized (items) {
            if (items.isEmpty()) {
                items.wait();
            }
            return items.poll();
        }
    }

    static void put(String item) {
        synchronized (items) {
            items.add(item);
            items.notify();
        }
    }

    public static void main(String[] args) {
        new Thread(() -> say("taker"), "taker").start();
        new Thread(() -> say("late"), "late").start();
        new Thread(() -> put("bread"), "putter").start();
    }

    static void say(String name) {
        try {
            System.out.println(name + " got " + take());
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
```

The fault is the `if` that should be a `while`: a woken thread does not check again.

## Steer multiple threads

`begin_all` returns multiple threads, each held at its start. Specify which thread runs when:

```python
world = determino.World()
jvm = world.java("classes", "Queue")
taker, late, putter = jvm.begin_all("taker", "late", "putter")

taker.run_alone()                                      # goes until it waits
putter.run_alone()                                     # puts the bread and wakes the taker
late.until("Queue.take:11")                        # comes just then, and has the lock first
world.run()
print(jvm.console)
```

```text
late got bread
taker got null
```

You can also steer multiple threads with `world.run`:

- `world.run(hold=[...])` lets all threads run except the held ones.
- `world.run(until=...)` stops when any thread reaches the given point.
- `world.run(hold=["worker", "time"])` holds the live thread of that name, and time. A name that no live thread has is an error that lists the names.
- `world.run(hold=["pool-*"])` holds every thread whose name matches the pattern, including threads that start during the run, such as the workers of a thread pool.
- `world.run(until={"pool-*": "Shop.pay"})` stops when a thread with such a name reaches the point; other threads pass it. A name without a pattern can also belong to a thread that has not started yet. `hold_at` takes names in the same way.
- `world.run(until=..., next_hit=True)` lets a thread already at the point pass it, and stops the next time a thread reaches the point. Without `next_hit`, such a run ends immediately after 0 steps.

### Hold each thread at a point

`world.run(hold_at=point)` holds each thread that reaches the point from then on, while the other threads continue. `ended.held` lists the held threads in the order they arrived. Use it to bring several threads to the same place, or to keep one thread at a line while the run continues:

```python
world = determino.World()
jvm = world.java("classes", "Queue")
ended = world.run(hold_at="Queue.take")               # both takers stand before the lock, and the bread is put
print([thread.name for thread in ended.held])
world.run()
print(jvm.console)
```

```text
['taker', 'late']
taker got bread
```

`putter` was not held, so it had called `notify` before a thread waited. `taker` still finds the bread, and `late` waits for the next one.

`hold_at` takes the same forms as `until`: one point, several points, or a dict that maps threads to their points. The threads are held only during this run. Pass `hold=ended.held` to the next run to keep them held.

### Find where two threads meet

To choose where to hold a thread, check what each thread would touch. `thread.accesses(point)` runs the thread alone in a copy of the world until the point and returns the values it loads and stores and the monitors it uses. `conflicts_with` compares two such results and lists the places where the thread order can matter: values that at least one of them stores to, and monitors that both use.

```python
world = determino.World()
jvm = world.java("classes", "Queue")
taker, late, putter = jvm.begin_all("taker", "late", "putter")

takes = late.accesses("returns Queue.take")
puts = putter.accesses("returns Queue.put")
print(takes.reached, puts.reached)
for conflict in takes.conflicts_with(puts):
    print(conflict.first, "|", conflict.second)
```

```text
False True
monitor 2 from Queue.take:7 | monitor 3 from Queue.put:16
loads 1 from java.util.ArrayDeque.isEmpty:657 | loads 2, stores 1 from java.util.ArrayDeque.addLast:304
```

Alone, `late` finds the queue empty and waits, so it does not reach its return: the result covers its stretch up to the wait. Each line is one place: what the first thread did there and where it first did so, then the same for the second. `shared.name` names the place, such as `java.util.ArrayDeque@449896.tail`. The two threads meet at the queue's monitor and at its `tail`, which `late` reads to check whether the queue is empty and `putter` stores. The world itself has not moved: all three threads still stand at their starts. Objects that a thread creates on its stretch are left out, because no other thread had them at the start.

`accesses` reports one path for each thread, the one it takes alone from this moment. A thread that would take another branch after the other's store touches other places there.

## List the data races of a run

`world.detect_races()` checks every access from then on. `world.races()` lists the data races from runs since then: pairs of accesses to one field or array element, from two threads, at least one of them a store, that nothing orders. This program shares an `ArrayList` without a lock and a counter with a lock:

```java
import java.util.*;

class Bakery {
    static final List<String> orders = new ArrayList<>();
    static int count;

    static void order(String what) {
        orders.add(what);
        synchronized (orders) { count++; }
    }

    public static void main(String[] args) throws Exception {
        Thread ann = new Thread(() -> order("bread"), "ann");
        Thread bob = new Thread(() -> order("cake"), "bob");
        ann.start(); bob.start();
        ann.join(); bob.join();
        System.out.println(orders + " " + count);
    }
}
```

```python
world = determino.World()
world.java("classes", "Bakery")
world.detect_races()
world.run()
for race in world.races():
    print(race.name.split("@")[0], race.first.op, race.second.op, race.first.location.split(" from ")[1])
```

The console shows `[bread, cake] 2`. This run completed without error, yet it still shows the race. `print(race)` prints the value, and for each access the thread, the place, and the step:

```
java.util.ArrayList@449896.size: store by ann at java.util.ArrayList.add:457 from Bakery.order:8, step 5210; load by bob at ...
```

The rules are those of the Java memory model. Monitors, volatile accesses, compare-and-swaps, `VarHandle` modes, and `Thread.start` order accesses. `count` is not listed because both threads take the monitor. It does not matter which access came first in this run, so one plain run is often enough. However, only accesses that the run made are compared. Code that did not run shows nothing, and two threads that happened to use a lock one after the other are ordered by it. Try other schedules with `chaos`.

Two threads that hold a `ReadWriteLock` or a `StampedLock` for reading can hold it at the same time. A race between them is reported even if one released the lock before the other took it, for example when a `get` updates a counter, or a `LinkedHashMap` in access order.

In a large program, name the package under test: `world.detect_races(package="org.example.cache")`. The world then notes only accesses by the methods of that package and accesses to its objects, but all locks and volatile accesses still order the threads. Without `package`, it keeps a note of some 300 bytes for each field and array element that the program has touched and can still reach, which can take several gigabytes for a server.

`world.races_report("org.example")` prints the races and the [updates that can be lost](#list-the-updates-that-can-be-lost) of a package, with one line for each field and pair of places and the most frequent last. If an exception ended a thread, the last lines say so: a program that stopped early has few races to show. `races` and `lost_updates` accept `package=` too.

A `final` field is listed only if its object was visible to another thread too early: the thread read the field before the constructor stored it, or while the constructor was still running. This happens when a constructor registers `this` as a listener or starts a thread. Java then does not promise that the thread sees the field's value. If the constructor had finished before the read, the pair is left out, even if `this` was visible before. To test a constructor, run until the call that makes `this` visible has returned, and hold that thread while the others run.

A race is not always a fault, and a program without data races can still have the wrong order. For example, a check and an update in two `synchronized` blocks do not race. To see what a race can lead to, hold one thread at `race.first` and run the other. Intentional races within the JDK's own concurrent classes are left out.

Memory allocated via `Unsafe.allocateMemory` (including direct buffers) is checked like fields and named `memory@4096+8` (block address and offset). Plain accesses to mapped files are not checked, but volatile accesses and compare-and-set operations in mapped files do order threads.

A single run detects a race regardless of which access happened first, unless something in that run ordered the two accesses. Internal JVM locks and tables used for class loading or lambda linking (where a loading or linking frame sits between the program's method and the lock) do not establish ordering here, because which thread acquires them first is accidental. Class initialization orders threads per the Java Language Specification: a thread using a class waits for its static initializer, though a thread that does not wait (such as one started by the initializer itself) can race with it until it finishes. A lock acquired by both threads for an unrelated reason (such as printing) also introduces ordering; [`potential_races`](#list-races-that-a-lock-hides-by-chance) lists races hidden by such locks. If an expected race is still missing, hold both threads until both arrive before letting either proceed:

```python
world = determino.World()
world.java("classes", "Bakery")
first = world.run_to("Bakery.order")
world.run(until="Bakery.order", hold=[first])
world.detect_races()
world.run()
```

### List calls that only one thread at a time may make

Some classes allow only one caller at a time: a single-consumer queue, an iterator, a parser. If every field of such a class is volatile, concurrent calls from two threads cause no data race on a field. List those methods with `exclusive_calls`, and `world.races()` also reports any pair of calls on the same object, from two threads, with nothing ordering them:

```java
import java.util.concurrent.atomic.AtomicReferenceArray;

class Ring {
    final AtomicReferenceArray<String> slots = new AtomicReferenceArray<>(4);
    volatile int head, tail;

    void offer(String s) { slots.set(tail, s); tail = tail + 1; }

    /** For one consumer thread. */
    String poll() {
        String s = slots.get(head);
        if (s != null) { slots.set(head, null); head = head + 1; }
        return s;
    }

    public static void main(String[] args) {
        Ring ring = new Ring();
        ring.offer("a");
        ring.offer("b");
        new Thread(() -> System.out.println(ring.poll()), "ann").start();
        new Thread(() -> System.out.println(ring.poll()), "bob").start();
    }
}
```

```python
world = determino.World()
world.java("classes", "Ring")
world.detect_races(package="Ring", exclusive_calls="Ring.poll")
world.run()
for race in world.races():
    print(race.name.split("@")[0], race.first.op, race.first.name, "|", race.second.op, race.second.name)
```

```text
Ring call ann | call bob
```

- `exclusive_calls` takes a single name or a list: a method, or a class for all its methods. Methods of subclasses and implementations count as well. Constructors are excluded. If no loaded class has the method, the result of `world.run` says so.
- Each method excludes itself. To make methods mutually exclusive with each other, group them in a tuple: `exclusive_calls=[("Ring.poll", "Ring.clear")]`.
- A call lasts until the method returns. Calls that follow each other are ordered as accesses are: by a lock around them, by a `join`, or by a volatile field that one thread writes after its call and the other reads before its own.
- A `synchronized` method serializes its own calls. A lock acquired inside the method body does not order the calls themselves.
- To see what two such calls lead to, delay a thread within the method with [`world.each_delayed_hit`](#delay-each-hit-of-a-point) and a line, such as `Ring:12`.

#### Check that your listener is never called by two threads at once

Many libraries promise that they call your listener, subscriber, or handler from one thread at a time. A single run rarely shows whether they keep the promise, because the calls are short and seldom meet. Hold a thread inside the callback instead, and let the others continue:

```java
import java.util.concurrent.atomic.AtomicReference;

class Feed {
    interface Listener {
        void onItem(String item);
        void onClose();
    }

    static class Printer implements Listener {
        public void onItem(String item) { System.out.println(item); }
        public void onClose() { System.out.println("closed"); }
    }

    final AtomicReference<String> state = new AtomicReference<>("idle");
    final Listener listener = new Printer();

    void send(String item) {
        if (state.compareAndSet("idle", "busy")) {
            listener.onItem(item);
            state.compareAndSet("busy", "idle");
        }
    }

    /** Doesn't look at whether another thread is in `onItem`. */
    void close() {
        state.getAndSet("closed");
        listener.onClose();
    }

    public static void main(String[] args) throws Exception {
        Feed feed = new Feed();
        new Thread(() -> feed.send("news"), "ann").start();
        Thread.sleep(1000);
        new Thread(feed::close, "bob").start();
    }
}
```

```python
CALLBACKS = ("Feed.Listener.onItem", "Feed.Listener.onClose")

def calls_at_once(world):
    world.run()
    return [f"{r.first.name} and {r.second.name}: {r.name.split('.')[-1]}" for r in world.races()]

world = determino.World()
world.java("classes", "Feed")
world.detect_races(package="Feed", exclusive_calls=[CALLBACKS])
for hit in world.each_delayed_hit("Feed.Listener.onItem", calls_at_once).different:
    print(f"{hit.thread} held in onItem:", *hit.outcome)
```

```text
ann held in onItem: ann and bob: onClose()
```

Here, a plain run has no such calls: `ann` sets the state after `onItem`, and `bob` takes it over before `onClose`, so the calls are in order. The delay shows that `close` never waits. The tuple makes the callbacks exclude each other, and an interface covers all of its implementations. Without `seconds`, the others' time-outs fire during the delay. This also covers a library that ends a slow listener when time is up.

### List races that a lock hides by chance

A lock can order two accesses that it does not guard. In this program, `first` writes `count` outside its lock and `second` reads it outside the lock:

```java
import java.util.*;

class Till {
    static final List<String> log = new ArrayList<>();
    static int count;

    static void note(String what) {
        synchronized (log) { if (what.length() > 20) log.add(what); }
    }

    public static void main(String[] args) throws Exception {
        Thread first = new Thread(() -> { count = 1; note("first"); }, "first");
        Thread second = new Thread(() -> { note("second"); System.out.println(count); }, "second");
        first.start(); second.start();
        first.join(); second.join();
    }
}
```

If `first` takes the lock before `second`, the write happens before the read, and `races` does not list the pair. The next run can take the lock in the other order. Pass `include_potential=True` to look for these *potential races*, and list them with `world.potential_races()`:

```python
import determino

world = determino.World()
world.java("classes", "Till")
world.detect_races(package="Till", include_potential=True)
world.run(hold=["second*"])
world.run()
print(len(world.races()))
for race in world.potential_races():
    print(race.name, race.first.op, race.second.op)
```

This prints `0` and `Till.count store load`. The list works well with a run in which one thread follows the other, as here. Such a run reaches much code, but its locks hide most of its races.

- The locks are monitors and `ReentrantLock`. The loading of a class counts too, because the first thread to need a class loads it.
- A pair is not listed if one lock guards both accesses. It is also not listed if the lock hands something over: both threads use the same value inside the lock, and at least one of them writes it. Examples are `ready = true` before `notifyAll()`, and a queue.
- A listed pair is a candidate, not a race of this run. `world.happens_before(race.first, race.second)` shows the lock that ordered the two, and [`world.try_race`](#try-the-other-orders-of-a-race) runs the other orders.

### List the updates that can be lost

A program can lock every access to a value and still lose an update. Here, each method takes the lock, but no lock is held from the read to the write:

```java
class Stock {
    static int left = 10;
    static synchronized int left() { return left; }
    static synchronized void setLeft(int n) { left = n; }
    static void sell() { setLeft(left() - 1); }

    public static void main(String[] args) throws Exception {
        Thread ann = new Thread(Stock::sell, "ann");
        Thread bob = new Thread(Stock::sell, "bob");
        ann.start(); bob.start();
        ann.join(); bob.join();
        System.out.println(left());
    }
}
```

`world.lost_updates()` lists these updates from the same runs as `world.races()`. Each entry has the thread's `load`, its `store`, and the `other` thread's store that can happen between them:

```python
world = determino.World()
machine = world.java("classes", "Stock")
start = world.copy()
world.detect_races()
world.run()
for update in world.lost_updates():
    print(update.name, update.load.location, update.store.location, "|", update.other.name)
```

```text
Stock.left Stock.left:3 Stock.setLeft:4 | bob
```

That run printed `8`. To see the lost update, hold one thread at the store and let the other finish:

```python
ann = start.run_to("Stock.setLeft")
start.run(hold=[ann])
start.run()
print(start.machines[0].console)
```

The console shows `9`.

[`world.try_race`](#try-the-other-orders-of-a-race) does this for every entry.

`lost_updates` considers values whose accesses are all volatile, or all under one monitor or `ReentrantLock`. That includes `count++` on a volatile field and `set(get() + 1)` on an `AtomicInteger`. It does not list a thread that reads the value again under the lock before writing. It also does not list a compare-and-swap. An entry is a possibility, not a verdict: the written value may not depend on the value that was read.

### Try the other orders of a race

`world.try_race(race, outcome)` checks whether the other orders of a race change the outcome. Many races do no harm. This method runs the program once for each other order of the two accesses and compares the outcomes. Pass an entry from `races()` or `lost_updates()`, and an `outcome` function that runs the program to its end and returns what matters:

```python
world = determino.World()
world.java("classes", "Stock")
watched = world.copy()
watched.detect_races()
watched.run()

def left(world):
    world.run()
    return world.machines[0].console

for race in watched.races() + watched.lost_updates():
    print(world.try_race(race, left))
```

```text
Stock.left: load by ann at Stock.left:3, step 1236; store by ann at Stock.setLeft:4, step 1246; in between: store by bob at Stock.setLeft:4, step 1386
2 orders; 2 differ from the baseline '8\n'
ann held between its load at Stock.left:3 and its store at Stock.setLeft:4, the others go past the other access: '9\n'
ann held between its load at Stock.left:3 and its store at Stock.setLeft:4, the others go until they all wait: '9\n'
```

In each run, determino holds one thread just before its access. The other threads continue until one of them performs the other access, or until they all wait: for the held thread, for one another, or for time to pass. The held thread then continues, and `outcome` runs the rest. `tried.different` lists the runs whose outcome differs from the baseline. `run.unreached` explains why an order could not be reached, for example because the other thread waits for the held thread.

For a lost update, the thread is held after its load, at a moment when it does not hold the lock that the other thread needs.

`races` lists the same races for every memory model, because it follows the Java memory model and not the processor. What a race can do depends on the processor, so run the program with the [memory model](memory-order.md) and word size you want to test:

- With `memory="arm"` or `"power"`, `try_race` also lets the processor defer the first store past the code that follows it. An object shared without synchronization can then appear before the stores of its constructor. It also lets the load return an older value, though its thread has already seen a later store: a flag that is set, and the data from before it. A lock or a volatile load between the two loads prevents this, and the order then names it as the reason.
- With `bits=32`, it also lets the other thread run between the two halves of a `long` or `double`, so the other thread reads a torn value.

```java
public class Greeting {
    static class Text { String words; Text() { words = "hello"; } }
    static Text shared;
    public static void main(String[] args) {
        new Thread(() -> shared = new Text(), "writer").start();
        new Thread(() -> { Text t = shared; System.out.println(t == null ? "nothing yet" : t.words); }, "reader").start();
    }
}
```

```python
world = determino.World()
world.java("classes", "Greeting", memory="arm")
watched = world.copy()
watched.detect_races()
watched.run()

def said(world):
    world.run()
    return world.machines[0].console

race = next(race for race in watched.races() if race.name.endswith(".words"))
print(*world.try_race(race, said).different, sep="\n")
```

```text
writer held before its store at Greeting$Text.<init>:2, the others go until they all wait: 'nothing yet\n'
writer defers its store at Greeting$Text.<init>:2, the others go past the other access: 'null\n'
```

The second line prints `null`: the reader saw the object, but not yet its field. With `memory="x86"` this order does not occur. A race found on x86 can therefore look harmless there and still fail on ARM.

The watched run is often a plain `run()`, but you can also direct it. Turn on `world.history` before the run, and call `try_race` on the world that ran. determino goes back to the access from there. Here, the writer runs to its end before the reader starts:

```python
world = determino.World()
world.java("classes", "Greeting", memory="arm")
writer = world.run_to("Greeting.lambda$main$0")
reader = world.run_to("Greeting.lambda$main$1", hold=[writer])
world.detect_races()
world.history = True
world.run(only=[writer])
world.run(only=[reader])
world.run()

text = next(race for race in world.races() if race.name.endswith(".words"))
print(*world.try_race(text, said).different, sep="\n")
```

This order shows more races on objects that are created when they are first needed: the second thread reads the object that the first thread made. In a plain run, both threads may create their own object, and neither reads the other's.

Without a recorded history, the entry must come from a plain `run()` on a copy of the same world, because `try_race` replays that run up to the access. For a program that never ends, such as a server, let both run for a set time, for example `world.run(seconds=5)`. It tries at most five orders per entry and does not search. If no run differs, these orders did no harm in this program. The race can still do harm with other data or together with another race.

### List every access to a field

`world.access_log` shows how a field got its value. It lists every load and store of the field so far, with the thread, the line, and the value:

```python
world = determino.World()
world.history = True
world.java("classes", "Stock")
ann = world.run_to("Stock.setLeft")
world.run(hold=[ann])
world.run()
for access in world.access_log("Stock.left"):
    print(access)
```

```text
28  main  store Stock.left: 10  at Stock.<clinit>:2
1236  ann  load Stock.left: 10  at Stock.left:3
1273  bob  load Stock.left: 10  at Stock.left:3
1282  bob  store Stock.left: 9  at Stock.setLeft:4
1374  ann  store Stock.left: 9  at Stock.setLeft:4
1553  main  load Stock.left: 9  at Stock.left:3
```

Each line starts with the step number. Both threads loaded `10`, so one sale is lost.

`world.history = True` records the steps of the run, and `access_log` replays them. This does not slow down the run itself. `"store Stock.left"` lists only stores. `"Till.balance"` lists that field in every object of the class. `"int[]"` lists the elements of all `int` arrays. A load is marked `stale` if it returned an older value than the last store wrote, for example because that store is still in another thread's [store buffer](memory-order.md).

### Show the progress of a long analysis

`access_log` and `stale_loads` replay the whole history, which can take minutes for a long run. `world.analyze` does the same replay in parts, so a program can show its progress or stop early. One replay can also answer several questions:

```python
analysis = world.analyze(races=True, stale_loads=True, access_log=["Stock.left"])
while not analysis.advance(1_000_000):
    print(f"{analysis.steps} of {analysis.total_steps} steps")
analyzed = analysis.world
print(len(analyzed.races()), len(analyzed.stale_loads()), len(analyzed.access_log("Stock.left")))
```

Because the history is replayed, the races are found even if the run was made without `detect_races`. The original world can be used meanwhile, and nothing done to it changes the analysis.

### Find out what orders two accesses

`world.happens_before(first, second)` shows why two accesses are not a data race. It lists the locks, volatile accesses, compare-and-swaps, and thread starts that put the second access after the first. The accesses come from `access_log`, `races`, or `lost_updates`:

```python
log = [entry.access for entry in world.access_log("Stock.left")]
print(world.happens_before(log[1], log[3]))
```

```text
1236  ann  load  at Stock.left:3
  1237  ann  unlock Stock.class  at Stock.left:3
  1272  bob  try lock Stock.class  at Stock.left:3
1282  bob  store  at Stock.setLeft:4
```

The order holds for this run. In another run the threads may take the lock in the opposite order. If nothing orders the two accesses, the result is `None`.

An order can also be a coincidence: a lock inside a logger or a shared counter orders two accesses in this run, although the program does not rely on it, and `races` then lists nothing. The chain shows which lock it was. To see the race, let the second thread pass that lock first.

### See when each thread ran

`world.timeline()` shows when each thread ran, and when it was runnable, blocked, or waiting. Here, two threads print three documents each, one page after the other, under a lock:

```java
class Press {
    static synchronized void print(int pages) {
        for (int i = 0; i < pages * 1000; i++) { Math.floorMod(i, 7); }
    }

    static void job() {
        for (int i = 0; i < 3; i++) { print(2); }
    }

    public static void main(String[] args) throws Exception {
        Thread ann = new Thread(Press::job, "ann");
        Thread bob = new Thread(Press::job, "bob");
        ann.start(); bob.start();
        ann.join(); bob.join();
        System.out.println("printed");
    }
}
```

```python
world = determino.World()
world.history = True
world.java("classes", "Press")
world.run()
print(world.timeline(72))
```

```text
steps 0 to 258327, about 3588 for each character
main  +WWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWW..+WWWWWWWWWWWWWWWWWWWWWWWWWWWWWWW+#
ann   ####################################
bob   ...+BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB+###################################
# running  + running part of the time  . runnable  B blocked  W waiting  T timed waiting
```

`bob` prints nothing until `ann` has finished all three documents: `ann` releases the lock and takes it again before `bob` can. Java's monitors do not promise a fair order.

The argument is the width of the chart. `world.timeline().threads` has the same as data: for each thread its `spans`, each with a `start`, an `end`, and a `state`. As for `access_log`, the history is replayed, and the world stays as it is.

### List every hit of a point

`world.trace(point)` runs a copy of the world and lists each time a thread reaches a point. It calls `show` with the thread at the point, and `when` selects which hits to include. The example uses a shop with two clerks who check the stock and then record the sale:

```java
class Shop {
    static int stock = 1;
    static int sold;

    static synchronized boolean inStock() { return stock > 0; }
    static synchronized void record(String customer) { stock--; sold++; }

    static void serve(String customer) {
        if (inStock()) {
            record(customer);
        }
    }

    public static void main(String[] args) throws Exception {
        Thread ann = new Thread(() -> serve("Dora"), "ann"), bob = new Thread(() -> serve("Eli"), "bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("sold " + sold + ", stock " + stock);
    }
}
```

```python
world = determino.World()
world.java("classes", "Shop")
for hit in world.trace("Shop.inStock", show=lambda thread: thread.calls[1].line):
    print(hit.number, hit.thread, hit.location, hit.shown)
```

`world.run` and `world.run_to` also accept `when`. A thread for which `when` returns false continues past the point:

```python
world.run_to("Shop.record", when=lambda thread: thread.evaluate("customer") == "Dora")
```

### Delay each hit of a point

`world.each_delayed_hit(point, outcome)` runs the program once for each hit of a point. In each run, it holds the thread that reaches the point until the other threads are idle. Then the held thread continues, and `outcome` finishes the run:

```python
def said(world):
    world.run()
    return world.machines[0].console.strip()

start = determino.World()
start.java("classes", "Shop")
print(start.each_delayed_hit("Shop.record", said))
```

```text
1 run with one hit delayed, 1 differs from the baseline 'sold 1, stock 0'
  hit 1, ann held at Shop.record:6: 'sold 2, stock -1'
```

Choose a point where a step of the program may arrive late: putting a message in a queue, writing to a journal, or storing a result. For messages between threads, choose the point where the sender puts the message in the queue. Holding the thread that handles messages delays all of them and preserves their order.

A held thread also delays everything that it does afterwards. In a program that passes messages, the thread that sends one often runs the sender's next steps too, so no other message can overtake this one. Pass `detach=True` to delay the call alone: a new thread makes it later, and the sender goes on as if the call were done. The point is then a method, and `return_value` is what the call returns to the sender. There is an example [below](#skip-or-repeat-each-call-of-a-method). `thread.detach_call(return_value)` does this once, and returns the new thread.

While the thread is held, time advances as far as the other threads need, so their timeouts expire. Pass `seconds=0` to see only what the other threads can do immediately. Use `when` to select hits, and `most` to limit their number (100 by default). If no thread reaches the point, `unreached` says why, and so does `print`: `0 runs …; the point was not reached; Shop has no method recort: did you mean record?`

Check `other_steps` of each entry in `runs` too: it is the number of steps that the other threads took while the thread was held. A run with many more steps than the rest had threads that stayed busy, for example two that resend each other the same message without a pause. Its outcome can still equal the baseline. `outliers` lists these runs, and `print` shows them after the ones that differ.

If the delayed thread holds a lock that the other threads need, they cannot go on during the delay, and the run says little about a late step. `print` then adds a line, such as `in 7 of 30 runs, the delayed thread held a lock that other threads waited for (blocking_hits)`. `blocking_hits` lists these runs, and `blocked_threads` in each entry names the threads. Choose a point before the lock is taken or after it is released.

In a large program, a sweep can take many minutes. Three options help:

- `show` works as in `world.trace`: its value is stored as `shown` in each entry and printed, so that you see which message or customer was delayed.
- `on_run=print` prints each run as soon as it ends.
- `shard=(1, 4)` tries only the first quarter of the hits. Start four processes with `(1, 4)` to `(4, 4)` to divide the runs between them.

`world.each_thrown_exception` accepts them too.

### Throw an exception at each hit of a point

`world.each_thrown_exception(point, outcome, exception)` runs the program once for each hit of a point, and in that run the thread throws an exception there. If the point is a method, one call of it fails per run and does nothing else. In this program, a waiter hands all waiting orders to the cook, and gives up at the first one that is refused:

```java
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

class Kitchen {
    static final ArrayDeque<Integer> waiting = new ArrayDeque<>(List.of(1, 2, 3));
    static int served;

    static void cook(int order) { served++; }

    static void handOver() {
        for (Integer order; (order = waiting.poll()) != null; ) cook(order);
    }

    public static void main(String[] args) {
        try {
            handOver();
        } catch (RejectedExecutionException e) {
            System.out.println(e.getMessage());
        }
        System.out.println(served + " served, " + waiting.size() + " waiting");
    }
}
```

```python
def said(world):
    world.run()
    return world.machines[0].console.splitlines()[-1]

start = determino.World()
start.java("classes", "Kitchen")
print(start.each_thrown_exception("Kitchen.cook", said, "java.util.concurrent.RejectedExecutionException", "no thread left"))
```

```text
3 runs with java.util.concurrent.RejectedExecutionException thrown, one per run, 3 differ from the baseline '3 served, 0 waiting'
  hit 1, main at Kitchen.cook:9: '0 served, 2 waiting'
  hit 2, main at Kitchen.cook:9: '1 served, 1 waiting'
  hit 3, main at Kitchen.cook:9: '2 served, 0 waiting'
```

In every run the refused order is lost, and nobody serves the ones after it. Such a failure is hard to bring about from outside, as a pool refuses a task only at certain moments. Choose a point where the exception can really occur: the call of an executor, of a listener, of a driver.

`thread.throw_exception(exception, message)` throws one exception in a thread that you have stopped.

### Skip or repeat each call of a method

A message can be lost, and it can arrive twice. `world.each_skipped_call(method, outcome)` runs the program once for each call of a method, and in that run the call does nothing and returns at once. `world.each_repeated_call(method, outcome)` makes the call twice in a row instead, with the same arguments. In this program, a warehouse books deliveries from a queue:

```java
import java.util.concurrent.LinkedBlockingQueue;

class Warehouse {
    static final LinkedBlockingQueue<Integer> deliveries = new LinkedBlockingQueue<>();
    static int stock;

    static boolean announce(int boxes) {
        return deliveries.offer(boxes);
    }

    static void book(int boxes) {
        stock += boxes;
    }

    public static void main(String[] args) throws Exception {
        Thread clerk = new Thread(() -> {
            try {
                for (int boxes; (boxes = deliveries.take()) > 0; ) {
                    book(boxes);
                }
                System.out.println("stock " + stock);
            } catch (InterruptedException e) {
                System.out.println("interrupted");
            }
        }, "clerk");
        clerk.start();
        for (int boxes : new int[] {5, 20, 0}) {
            if (!announce(boxes)) {
                System.out.println("not announced: " + boxes);
            }
        }
    }
}
```

```python
def said(world):
    world.run()
    return world.machines[0].console.strip()

start = determino.World()
start.java("classes", "Warehouse")
print(start.each_repeated_call("Warehouse.book", said))
print(start.each_skipped_call("Warehouse.announce", said, return_value=True))
```

```text
2 runs with one call repeated, 2 differ from the baseline 'stock 25'
  hit 1, clerk at Warehouse.book:12: 'stock 30'
  hit 2, clerk at Warehouse.book:12: 'stock 45'
3 runs with one call skipped, 3 differ from the baseline 'stock 25'
  hit 1, main at Warehouse.announce:8: 'stock 20'
  hit 2, main at Warehouse.announce:8: 'stock 5'
  hit 3, main at Warehouse.announce:8: ''
```

The clerk does not notice a delivery that arrives twice, and waits forever if the last message is lost. `return_value` is what the skipped call returns. Here the sender is told that all went well, as it would be if the message were lost later. Without `return_value`, the call returns `null`, 0 or `false`.

A message can also be late. `main` announces one delivery after the other, so holding `main` changes nothing: the later messages wait as well. With `detach=True`, only the call is late, and the later messages overtake it:

```python
print(start.each_delayed_hit("Warehouse.announce", said))
print(start.each_delayed_hit("Warehouse.announce", said, detach=True, return_value=True))
```

```text
3 runs with one hit delayed, 0 differ from the baseline 'stock 25'
3 runs with one hit delayed, 2 differ from the baseline 'stock 25'
  hit 1, main held at Warehouse.announce:8: 'stock 20'
  hit 2, main held at Warehouse.announce:8: 'stock 5'
```

Not every difference is a bug: compare each one with what the program promises. A method that must be idempotent, such as the handler of a queue that delivers at least once, should show no difference when it is repeated.

For any other change, `world.each_altered_hit(point, change, outcome)` calls your function `change` with the thread at each hit in turn. Here, one delivery at a time has a wrong number of boxes:

```python
def wrong(thread):
    thread.calls[0].change("boxes", -5)

print(start.each_altered_hit("Warehouse.book", wrong, said))
```

```text
2 runs with one hit altered, 2 differ from the baseline 'stock 25'
  hit 1, clerk at Warehouse.book:12: 'stock 15'
  hit 2, clerk at Warehouse.book:12: 'stock 0'
```

`thread.force_return(value)` and `thread.repeat_call()` do the same once, to a thread that you have stopped at the start of a method. `force_return` also works further on in a method, where it skips the rest.

### Wake each waiting thread for no reason

Java allows `Object.wait`, `Condition.await`, and `LockSupport.park` to return at any time for no reason. A `park` also returns at once if an `unpark` for an earlier wait of the same thread came too late. A wait therefore belongs in a loop that checks the condition and the remaining time. A test on a real JVM rarely shows that the loop is missing. `world.each_spurious_wakeup(outcome)` runs the program once for each wait and ends that wait at once:

```java
class Gate {
    private boolean open;

    synchronized void open() { open = true; notifyAll(); }

    synchronized boolean await(long millis) throws InterruptedException {
        if (!open) wait(millis);
        return open;
    }

    synchronized boolean awaitInLoop(long millis) throws InterruptedException {
        long end = System.nanoTime() + millis * 1_000_000;
        for (long left; !open && (left = end - System.nanoTime()) > 0; ) wait(left / 1_000_000 + 1);
        return open;
    }

    public static void main(String[] args) throws Exception {
        Gate gate = new Gate();
        Thread ann = new Thread(() -> {
            try {
                System.out.println(args.length == 0 ? gate.await(5000) : gate.awaitInLoop(5000));
            } catch (InterruptedException e) {
                System.out.println(e);
            }
        }, "ann");
        ann.start();
        Thread.sleep(1000);
        gate.open();
    }
}
```

```python
for arguments in ([], ["loop"]):
    world = determino.World()
    world.java("classes", "Gate", arguments=arguments)
    print(world.each_spurious_wakeup(lambda world: (world.run(), world.machines[0].console.strip())[1], package="Gate"))
```

```text
1 run with one spurious wake-up, 1 differs from the baseline 'true'
  hit 2, ann at Gate.await:7: 'false'
1 run with one spurious wake-up, 0 differ from the baseline 'true'
```

The hit numbers count every place where a thread blocks, including those left out. Include the elapsed time in the outcome if a limit matters: a wait that starts again with its full limit returns the right value too late. `package` selects the waits that your code or the library under test makes, directly or through the JDK. `thread.spurious_wakeup()` does the same once.

### Cost of race detection

A run with race detection takes the same steps as a run without it, but about three times more slowly.

## See how a run ended

`world.run` returns how the run ended. Check it: a run that reaches the step limit is not a pass.

- `ended.reason` is `"reached"` (a thread reached a point), `"idle"` (nothing else can happen; the cleaner threads of the JDK, which check a queue every minute, do not count), `"blocked"` (every thread that was to reach a point is blocked by a monitor that a held thread owns, so the run ends at once), or `"limit"` (the run did `max_steps` steps).
- `ended.steps_by_thread` lists the threads that took steps, busiest first, and `ended.seconds` is how far the world's time advanced.
- A run that ends at the limit prints both, as `<limit after 20000 steps: 99% sweeper; 5970 s of the world's time>`. That is the sign of a timer thread: while the other threads wait, time advances to the timer's next deadline, the timer runs, and it waits again. Hold `"time"` to make such a run rest.
- `ended.diagnostics` lists possible reasons why a run reached none of its points, and printing `ended` includes them. For example, a misspelled method gives `<idle after 5210 steps; Till has no method pai: did you mean pay?>`, and a thread that is waiting for a lock of a held thread gives `bob waits for Till@4711, held by ann, which is not runnable`. Only names in loaded classes are checked, so an entry about a class that the program loads later is not an error.
- `print(world.where())` prints one line for each thread: its name, whether it can go or what it waits for, and its innermost two calls outside the JDK.
- `thread.on_stack("Till.pay")` is true if the thread is inside a call to that method.

### Find out why a run does not end

A run that reaches its step limit names each thread that is busy-waiting: a thread repeating the same steps without changing the program state. The message reports the line of the loop and the values that the loop reads:

```java
class Poller {
    static volatile boolean ready;

    static void await() {
        while (!ready) {
            Thread.onSpinWait();
        }
    }

    public static void main(String[] args) {
        new Thread(Poller::await, "poller").start();
    }
}
```

```python
world = determino.World()
world.java("classes", "Poller")
ended = world.run(max_steps=1_000_000)
print(*ended.diagnostics)
```

```text
poller is busy-waiting at Poller.await:5, reading Poller.ready = false
```

The reported value is what another thread has to change. `print(ended)` shows the same text after the reason and the number of steps. A loop that counts its turns, or makes any other lasting change, is not reported. Runs of fewer than 100,000 steps are not reported either.

Another cause is the clock. Time stands still while any thread can run, so a program that waits for the clock to move on, and keeps a thread busy meanwhile, never sees it move. This timer checks its deadline with `<`. It wakes up at exactly the deadline, finds nothing left to wait for, and sleeps for 0 nanoseconds, forever. On a real JVM, it needs one more round at most:

```java
import java.util.concurrent.locks.LockSupport;

public class EggTimer {
    public static void main(String[] args) {
        long deadline = System.nanoTime() + 180_000_000_000L;
        while (deadline - System.nanoTime() >= 0) {
            LockSupport.parkNanos(deadline - System.nanoTime());
        }
        System.out.println("ready");
    }
}
```

The run says so: `main is busy-waiting at EggTimer.main:6, and time does not advance while it runs`. With `pace=1`, each step of a thread takes a nanosecond, and the loop ends:

```python
for pace in 0, 1:
    world = determino.World()
    machine = world.java("classes", "EggTimer", pace=pace)
    print(world.run(max_steps=1_000_000).reason, machine.console.splitlines())
```

```text
limit []
idle ['ready']
```

### Find threads that nothing can wake

A run also names each leaked thread: a thread that waits without a time limit for an object that no other thread can reach, so nothing can wake it. Typical cases are a future that the program forgot to complete, and the worker of a thread pool that was never shut down:

```java
import java.util.concurrent.CompletableFuture;

class Orders {
    static void send(CompletableFuture<String> reply) {
        try {
            throw new IllegalStateException("queue full");
        } catch (IllegalStateException e) {
            System.out.println("not sent: " + e.getMessage());  // reply.completeExceptionally(e) is missing
        }
    }

    public static void main(String[] args) {
        CompletableFuture<String> reply = new CompletableFuture<>();
        send(reply);
        reply.join();
    }
}
```

```python
world = determino.World()
world.java("classes", "Orders")
ended = world.run()
print(ended.reason, *[thread.name for thread in world.leaked_threads()])
```

```text
idle main
```

`print(ended)` and `print(world.stop_reason())` show the object that the thread waits for. A thread is not reported while another thread or a static field still refers to that object, even if nothing would use it. An interrupt can still wake a leaked thread, if the program kept its `Thread` object.

### Find calls that are not paired

What a program acquires, it should release, and only once. You name the two methods, and `world.unpaired_calls(acquire, release)` lists the calls of one without the other:

```java
import java.util.ArrayDeque;

class Desk {
    static class Key {}

    static final ArrayDeque<Key> board = new ArrayDeque<>();

    static synchronized Key take() { return board.poll(); }
    static synchronized void hangUp(Key key) { board.add(key); }

    static void clean(boolean isLocked) {
        Key key = take();
        if (isLocked) {
            return;  // the key is not hung up
        }
        hangUp(key);
    }

    public static void main(String[] args) {
        board.add(new Key());
        board.add(new Key());
        clean(false);
        clean(true);
    }
}
```

```python
world = determino.World()
world.history = True
world.java("classes", "Desk")
world.run()
for unpaired in world.unpaired_calls("Desk.take", "Desk.hangUp"):
    print("released twice" if unpaired.is_release else "not released", "by", unpaired.call.name, "at", unpaired.call.location)
```

```text
not released by main at Desk.clean:12
```

- Calls are paired by the object returned by `acquire`. `release` is called on that object or has it as an argument. If `acquire` returns no object, it is the one that `acquire` was called on, as for a semaphore.
- A call of `acquire` that returns null or false, or throws an exception, acquires nothing.
- Resources still held by a thread are also reported, so inspect `unpaired_calls` after the run finishes.

### Find missed notifications

A `notify` that no thread waits for is lost. If a thread begins to wait afterwards, it waits forever. A run that ends in this way says which notification was last:

```java
public class Letterbox {
    static final Object flap = new Object();

    static void post() {
        synchronized (flap) {
            flap.notifyAll();
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread carrier = new Thread(Letterbox::post, "carrier");
        carrier.start();
        carrier.join();
        synchronized (flap) {
            flap.wait();  // no condition is checked before
        }
    }
}
```

```python
world = determino.World()
world.history = True
world.java("classes", "Letterbox")
ended = world.run()
print(ended.reason)
for missed in world.missed_notifications():
    print(missed.thread.name, "waits at", missed.location)
    print(missed.notification.name, "notified at", missed.notification.location)
```

```text
idle
main waits at Letterbox.main:15
carrier notified at Letterbox.post:6
```

`print(ended)` and `print(world.stop_reason())` show the same one-line summary even without recorded history. `world.missed_notifications` covers `Condition.signal`, too, and needs a history.

- A thread is listed only if no later notification reached a waiting thread. Whether it should have had the notification is for you to judge.
- Waits with a time limit are not covered. A `LockSupport.unpark` is not lost: the next `park` returns at once.
- Threads that wait inside a class of the JDK are left out, such as a worker at an empty queue. `include_jdk=True` lists them.

### Find lock order inversions

`world.lock_order_inversions` lists the threads that acquire the same locks in different orders. If each thread gets its first lock before another gets its second, they deadlock. One run without a deadlock is enough to find this:

```java
public class Transfer {
    static class Account {
        int balance = 100;
    }

    static void transfer(Account from, Account to, int amount) {
        synchronized (from) {
            synchronized (to) {
                from.balance -= amount;
                to.balance += amount;
            }
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Account a = new Account(), b = new Account();
        Thread rent = new Thread(() -> transfer(a, b, 50), "rent");
        Thread refund = new Thread(() -> transfer(b, a, 20), "refund");
        rent.start();
        refund.start();
        rent.join();
        refund.join();
        System.out.println(a.balance + " " + b.balance);
    }
}
```

```python
world = determino.World()
world.history = True
machine = world.java("classes", "Transfer")
world.run()
print(machine.console, end="")
for inversion in world.lock_order_inversions():
    for acquisition in inversion.acquisitions:
        print(acquisition.acquired.access.name, "holds the lock from", acquisition.held.access.location)
        print("  and acquires the next at", acquisition.acquired.access.location)
```

```text
70 130
rent holds the lock from Transfer.transfer:7
  and acquires the next at Transfer.transfer:8
refund holds the lock from Transfer.transfer:7
  and acquires the next at Transfer.transfer:8
```

`print(inversion)` shows all of it on one line, with the locks. To see the deadlock itself, [hold each thread](#hold-each-thread-at-a-point) before it acquires its second lock.

An inversion is a potential deadlock, not a certain one:

- Inversions under a common lock cannot deadlock and are left out. `include_guarded=True` lists them, with the common lock as `guard`.
- Threads that cannot run at the same time, because one starts after the other was joined, are left out too.
- Other synchronization that prevents concurrent execution, such as a queue or a latch, is not considered.

This check covers `synchronized`, `ReentrantLock`, and the write lock of `ReentrantReadWriteLock`. Because no thread waits for a lock in `tryLock`, a lock acquired with `tryLock` is never reported as the second lock in an inversion. The same applies to `tryLock` with a time limit: the thread waits, but only until the limit expires, so no deadlock can result.

### Find files and connections that are never closed

`world.leaked_files` lists the files, sockets, selectors, and pipes that the program can no longer close, because it has lost the object:

```java
import java.io.*;

public class Report {
    static String title(String file) throws IOException {
        BufferedReader in = new BufferedReader(new FileReader(file));
        String line = in.readLine();
        if (line == null) {
            return "untitled";
        }
        in.close();
        return line;
    }

    public static void main(String[] args) throws IOException {
        try (Writer out = new FileWriter("first")) {
            out.write("Sales\n");
        }
        new File("second").createNewFile();
        System.out.println(title("first") + ", " + title("second"));
    }
}
```

```python
world = determino.World()
world.history = True
world.java("classes", "Report")
world.run()
for file in world.leaked_files():
    print(file)
    print(*file.stack[-2:], sep="\n")
```

```text
file /app/second, opened by main at Report.title:5, step 1
Report.title:5
Report.main:19
```

An empty file is never closed. Such a leak does not fail a test: the program works until it reaches the limit of open files, often days later. On a real JVM a garbage collection may close some of these files, which hides the leak.

A file that a static field or a running thread still refers to is not listed, because the program could still close it. Neither is what the JDK opened for itself. `include_reachable=True` and `include_jdk=True` list these too. After a process has ended, the list shows what was open at its end.

## Test both the fault and its fix

Run the same script against the faulty program and the fixed program, and assert both results, as at the [end of the tutorial](../tutorial.md#writing-a-regression-test). A test that checks only the fixed program still passes if it stops reaching the target point.

If a script cannot go on without reaching a point, use `world.run_to(point, hold=...)` in place of `world.run`: it returns the thread, or raises `NotReached` with how the run ended and where each thread stands. `thread.until` raises it too. Treat that as a failed test, not as a pass.

## Start once, copy often

Starting the JDK takes a quarter of a second. Do it once, and give each test a copy:

```python
import functools

@functools.cache
def ready():
    world = determino.World()
    world.java("classes", "Queue")
    return world

def test_one_taker_gets_the_bread():
    world = ready().copy()
    jvm, = world.machines
    world.run()
    assert "got bread" in jvm.console

test_one_taker_gets_the_bread()
```

A copy shares its memory with the original, page by page, until one of them stores to a page. Copying a world takes about a millisecond even when its programs use tens of megabytes, and the copies kept by the debugger take only the space of the pages that differ.

A server can take a minute to start. `determino.cached` starts it once and keeps the world in a file for subsequent test runs:

```python
def started(main):
    world = determino.World()
    world.java("classes", main)
    return world

world = determino.cached(started, "Queue")
```

Keep these rules in mind when you use `determino.cached`:

- `determino.cached` rebuilds the saved world when determino, the JDK, the classes, the function, or its arguments change.
- Pass anything else the function uses, such as an external variable, as an argument.
- Everything that follows continues from that single startup thread order, so keep what you want to test out of that function.
- `determino.cached` stores files in your cache directory, or in `DETERMINO_CACHE`.

## Go quickly to the code under test

A processor's memory model and exact intrinsics cost steps, even in parts of the run nobody tests. `fast_forward` omits them temporarily:

```python
world = determino.World()
jvm = world.java("classes", "Queue", memory="arm")
with jvm.fast_forward():
    world.run(until="Queue.take")
world.run()  # from here on with all that an ARM processor does
```

Inside a `fast_forward` block, every load and store takes effect immediately, and whole-array operations, such as unpacking a jar, take only a few steps. Everything that happens there can happen on a real JVM, but fewer outcomes are possible: a fault that needs a delayed store will not appear in that part.

End the `fast_forward` block before the code under test begins. It pairs well with `determino.cached`: save the world as it is at the end of the `fast_forward` part.

## Profile slow tests

A slow test executes many steps. A profile shows which methods take them:

```python
world = ready().copy()
with world.profile() as p:
    world.run()
print(p)
```

Profiling does not change the run. Use the profile `p` to inspect step counts:

- `print(p)` prints a table of the methods with the most steps.
- `p.by("total")` gives each method's steps including everything it called.
- `p.save(path)` writes a file for a flame graph.

In a world with a history (`world.history = True` before the run), `world.history_profile()` gives the same profile after the run.

Hashing, compression, and other work that a real JVM does in a few instructions can take most of the steps. [`machine.intrinsic`](../reference/emulated/compiler.md) executes those at once.

## Run your tests

Tests are ordinary functions, so run them with `pytest` or `unittest`:

- Compile the classes first, and pass `-g` for local variable names.
- In CI, give the runner the same version of determino and a known JDK version, because line numbers and steps inside the JDK itself differ between updates.

## See also

[About fifty well-known faults](../../examples/concurrency/cases.py) in small programs (lost updates and wakeups, locks in the wrong order, objects published too early), each with a script that goes straight to the fault.
