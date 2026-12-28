# See memory out of order

Give the machine the memory of a processor, and stores and loads can take effect in a different order than in the source.

## x86: a store that waits

```java
public class Dekker {
    static int x, y;

    public static void main(String[] args) {
        new Thread(() -> { x = 1; System.out.println("y: " + y); }, "a").start();
        new Thread(() -> { y = 1; System.out.println("x: " + x); }, "b").start();
    }
}
```

One of the two threads should see the other's 1, regardless of which runs first. On x86, a store stays in the processor's buffer for a while, and later loads do not wait for it:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Dekker", memory="x86")
a, b = jvm.begin_all("a", "b")
a.until("load Dekker.y")              # its store of x has been done, but is still on its way
b.until("load Dekker.x")
print(jvm.static("Dekker.x"))         # what memory has now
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

Make `x` and `y` volatile, and `until` reaches the loads only after the stores are in memory. A fence stands between the stores and the loads.

## ARM: a store that overtakes another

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

An ARM processor may execute the store of `ready` before the store of `data`. `put_off` marks the thread's next operation to be performed later:

```python
world = determino.World()
jvm = world.java("classes", "Flag", memory="arm")
writer, reader = jvm.begin_all("writer", "reader")
writer.until("store Flag.data").put_off()
writer.until("store Flag.ready").step()
world.run(hold=[writer])
print(jvm.console)
```

```text
data: 0
```

`older()` is the load counterpart: it makes a load read an older value instead of the newest one. If the processor does not allow either operation at that point, for example because `ready` is volatile, you get `NotReached`.

## Which memory to choose

| `memory=` | For |
|---|---|
| `"plain"` | threads take turns and all see each store immediately; the default and the fastest |
| `"x86"` | Intel and AMD |
| `"arm"` | ARM servers, Macs, and phones: what the architecture allows |
| `"power"` | IBM's POWER, where a store can reach one thread before another |

Other options exist, for example for one kind of ARM core: [memory](../reference/emulated/memory.md). What the *compiler* reorders is separate: [compiled code](compiled-code.md).

## Which steps are available

`world.can()` lists everything that can happen next, including pending stores. `world.step(...)` executes one of them. `jvm.views("Dekker.x")` shows what each thread may load now and what is still pending. `jvm.look("memory")` shows everything that is waiting. `jvm.settle()` writes all pending stores to memory at once.
