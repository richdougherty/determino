# See memory out of order

Give a program the memory of a processor so that stores and loads can take effect in a different order than in the source.

## x86: a store waits in the buffer

In `Dekker`, two threads each write one static field and read the other:

```java
public class Dekker {
    static int x, y;

    public static void main(String[] args) {
        new Thread(() -> { x = 1; System.out.println("y: " + y); }, "a").start();
        new Thread(() -> { y = 1; System.out.println("x: " + x); }, "b").start();
    }
}
```

One of the two threads should see the other's `1`, regardless of which runs first. On x86, a store stays in the processor's buffer for a while, and later loads do not wait for it.

Pass `memory="x86"` to `world.java` to run with x86 memory and stop each thread at its load:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Dekker", memory="x86")
a, b = jvm.begin_all("a", "b")
a.until("load Dekker.y")              # its store of x has been done, but is still on its way
b.until("load Dekker.x")
print(jvm.static_field("Dekker.x"))         # what memory has now
a.step()
b.step()
world.run()
print(jvm.console)
```

```text
0
y: 0
x: 0
```

If you make `x` and `y` `volatile`, `until` reaches the loads only after the stores are in memory. A fence stands between the stores and the loads.

## ARM: a store overtakes another

In `Flag`, one thread writes `data` and then `ready`, and the other reads `data` if `ready` is `true`:

```java
public class Flag {
    static int data;
    static boolean ready;

    public static void main(String[] args) {
        new Thread(() -> { data = 42; ready = true; }, "writer").start();
        new Thread(() -> { if (ready) System.out.println("data: " + data); }, "reader").start();
    }
}
```

An ARM processor may execute the store of `ready` before the store of `data`. Pass `memory="arm"` to `world.java`, and call `defer()` to mark a thread's next operation to be performed later:

```python
world = determino.World()
jvm = world.java("classes", "Flag", memory="arm")
writer, reader = jvm.begin_all("writer", "reader")
writer.until("store Flag.data").defer()
writer.until("store Flag.ready").step()
world.run(hold=[writer])
print(jvm.console)
```

```text
data: 0
```

`load_older()` is the load counterpart: it makes a load read an older value instead of the newest one. If the processor does not allow either operation at that point, for example because `ready` is `volatile`, you get `NotReached`.

## Find the loads that were stale

`world.stale_loads()` lists the loads that returned an older value than another thread had already stored, each with the store it missed. You do not have to name a field:

```python
world = determino.World()
world.history = True
jvm = world.java("classes", "Dekker", memory="x86")
a, b = jvm.begin_all("a", "b")
a.until("load Dekker.y")
b.until("load Dekker.x")
a.step()
b.step()
world.run()
for load in world.stale_loads():
    print(load)
```

```text
Dekker.y: a loaded 0 at Dekker.lambda$main$0:5, step 7655, but b had stored 1 at Dekker.lambda$main$1:6, step 7651
Dekker.x: b loaded 0 at Dekker.lambda$main$1:6, step 7656, but a had stored 1 at Dekker.lambda$main$0:5, step 7617
```

`world.history = True` records the steps of the run, and `stale_loads` replays them. A stale load is not an error in itself: whether the program can handle the older value depends on the program. After a failed run with [`chaos`](chaos.md) on ARM or POWER, the list shows which fields to examine first. [`world.access_log(field)`](tests.md#list-every-access-to-a-field) then lists every access to one of those fields.

## Which memory to choose

Pass `memory=` to `world.java` to choose the memory model:

| `memory=` | For |
|---|---|
| `"plain"` | threads take turns and all see each store immediately; the default and the fastest |
| `"x86"` | Intel and AMD |
| `"arm"` | ARM servers, Macs, and phones: what the architecture allows |
| `"power"` | IBM's POWER, where a store can reach one thread before another |

Other options exist, for example for one kind of ARM core: [memory](../reference/emulated/memory.md). What the *compiler* reorders is separate: [compiled code](compiled-code.md).

## Which steps are available

You can inspect and control available steps and pending stores:

- `world.possible_steps()`: lists everything that can happen next, including pending stores.
- `world.step(...)`: executes one of the possible steps.
- `jvm.views("Dekker.x")`: shows what each thread may load now and what is still pending.
- `jvm.look("memory")`: shows everything that is waiting.
- `jvm.flush_stores()`: writes all pending stores to memory at once.
