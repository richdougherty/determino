# See memory out of order

Give the machine the memory of a processor, and stores and loads can take effect in another order than the source has them.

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

One of the two should see the other's 1, whoever comes first. On x86 a store waits in the processor's buffer for a while, and later loads don't wait for it:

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

Make `x` and `y` volatile, and `until` comes to the loads only once the stores are in memory: a fence stands between them.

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

An ARM processor may do the store of `ready` before that of `data`. `put_off` says that what a thread stands before is done later:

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

`older()` is the other half: a load that gets an older value than the newest. If the processor may not do either at that place, for example because `ready` is volatile, you get `NotReached`.

## Which memory to choose

| `memory=` | For |
|---|---|
| `"plain"` | threads take turns and all see each store at once; the default, and the fastest |
| `"x86"` | Intel and AMD |
| `"arm"` | ARM servers, Macs, phones: what the architecture allows |
| `"power"` | IBM's POWER, where a store can reach one thread before another |

There are more, for example for one kind of ARM core: [memory](../reference/emulated/memory.md). What the *compiler* moves is a matter of its own: [compiled code](compiled-code.md).

## Which steps are there now

`world.can()` lists everything that can happen next, stores on their way included, and `world.step(...)` does one of them. `jvm.views("Dekker.x")` says what each thread may load now, and what is still on its way; `jvm.look("memory")` shows all that waits. `jvm.settle()` brings all stores to memory at once.
