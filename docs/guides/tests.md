# Write a test

A test with determino takes the program to one moment and says what must be so there, or afterwards. It fails the same way each time, or never.

## Say where a thread is to stop

```python
import determino

world = determino.World()
jvm = world.java("classes", "Queue")
taker = jvm.begin("taker")
taker.until("Queue.take:9")
```

`until` takes a method (`"Queue.take"`), a line (`"Queue.take:9"`), an instruction (`"Queue.take@16"`), a step on a field (`"store Queue.items"`) or the making of an object (`"new Node"`). [Points and steps](../reference/points-and-steps.md) has them all. A name of a field outlasts changes to the source better than a line does.

This is the program:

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

Its fault is the `if` that should be a `while`: a thread that is woken doesn't look again.

## Steer several threads

`begin_all` gives several threads, each held at its very beginning. Then say who goes when:

```python
world = determino.World()
jvm = world.java("classes", "Queue")
taker, late, putter = jvm.begin_all("taker", "late", "putter")

taker.alone()                                      # goes until it waits
putter.alone()                                     # puts the bread and wakes the taker
late.until("Queue.take:11")                        # comes just then, and has the lock first
world.run()
print(jvm.console)
```

```text
late got bread
taker got null
```

`world.run(hold=[...])` lets all but some go on. `world.run(until=...)` stops at a point, whichever thread comes there.

## Hold the fault and its mend

Run one script against the faulty program and the mended one, and assert both results, as at the [end of the tutorial](../tutorial.md#writing-a-regression-test). A test that only checks the good one passes just as well when it no longer reaches the place.

If the script can't reach a point it raises `NotReached` and says where the thread stands. Treat that as a failed test, not as a pass.

## Start once, copy often

The JDK's own start takes a quarter of a second. Do it once, and give each test a copy:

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

A server can take a minute to start. `determino.kept` does it once and keeps the world in a file, for the next run of the tests too:

```python
def started(main):
    world = determino.World()
    world.java("classes", main)
    return world

world = determino.kept(started, "Queue")
```

It is made anew when determino, the JDK, the classes, the function or what it is given has changed. Whatever else the function uses, such as a variable from outside, has to be given to it. All that comes after goes on from that one order of the start, so leave out of it what you want to test. The files are in your folder for caches, or in `DETERMINO_KEPT`.

## Go quickly to the part under test

A processor's memory model and exact intrinsics cost steps, also in parts of the run that nobody tests. `quick` leaves them out for a while:

```python
world = determino.World()
jvm = world.java("classes", "Queue", memory="arm")
with jvm.quick():
    world.run(until="Queue.take")
world.run()  # from here on with all that an ARM processor does
```

Within it every load and store happens at once, and work on whole arrays, such as unpacking a jar, takes a few steps. All that happens there can happen on a real JVM, but there are fewer ways for it to go: a fault that needs a store to be late won't show in that part. So end it before the code under test begins. It goes well with `determino.kept`: keep the world as it is at the end of the quick part.

## See where the steps go

A test that is slow does many steps, and a profile says in which methods:

```python
world = ready().copy()
with world.profile() as p:
    world.run()
print(p)
```

This prints a table of the methods with the most steps. `p.by("within")` gives the steps of each with all that it called, and `p.save(path)` writes a file for a flame graph. The run is the same as without a profile. Hashing, compression and other work that a real JVM does with a few instructions can take most of the steps: [`machine.intrinsic`](../reference/emulated/compiler.md) does those at once.

## Run it

These are ordinary functions, so `pytest` or `unittest` runs them. Compile the classes first: `-g` for names of locals. In CI the machine needs the same version of determino and a JDK of a known version, since line numbers and steps within the JDK's own code differ between updates.

## See also

[Some fifty well-known faults](../../python/examples/run.py) in small programs (lost updates and wakeups, locks in the wrong order, objects published too early), each with a script that goes straight to the fault.
