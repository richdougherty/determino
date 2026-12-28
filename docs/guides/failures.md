# Let things fail

A call can overflow the stack, a new object can find no room, or a thread can fail to start. On a real JVM, these failures happen at moments you cannot choose. Here you choose when they happen.

## Memory that runs out in the middle

This pool counts its places with a semaphore:

```java
import java.util.concurrent.Semaphore;

public class Pool {
    static final Semaphore places = new Semaphore(1);

    static byte[] borrow() throws InterruptedException {
        places.acquire();
        return new byte[1024];
    }

    public static void main(String[] args) throws InterruptedException {
        Thread first = new Thread(() -> {
            try {
                borrow();
            } catch (InterruptedException | OutOfMemoryError e) {
                System.out.println(e.getMessage());
            }
        }, "first");
        first.start();
        first.join();
        System.out.println("places left: " + places.availablePermits());
    }
}
```

Stop the thread after it takes a place, advance to the next new object, and make it fail:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Pool")
first = jvm.begin("first").until("Pool.borrow:8")
first.until_it_can_fail("heap").fail()
world.run()
print(jvm.console)
```

```text
Java heap space
places left: 0
```

The thread survived the error, and the place is gone for good.

| | then `fail()` gives |
|---|---|
| `until_it_can_fail("heap")` | `OutOfMemoryError` at the next new object |
| `until_it_can_fail("stack")` | `StackOverflowError` at the next call |
| `until_it_can_fail("start")` | `OutOfMemoryError: unable to create native thread` at the next `Thread.start` |

`until("new Node")` stops at the creation of one kind of object. To really run out of heap, give the machine a limit in bytes: `world.java(..., heap=8_000_000)`. A thread's stack ends on its own, about where a real JVM's interpreter does: [Running out of stack and memory](../reference/emulated/jvm.md#running-out-of-stack-and-memory).

## The collector, at the worst moment

With `gc=True`, the garbage collector can run between any two steps.

```java
import java.lang.ref.WeakReference;

public class Weak {
    public static void main(String[] args) {
        Object value = new Object();
        WeakReference<Object> weak = new WeakReference<>(value);
        if (weak.get() != null) {
            System.out.println(weak.get());
        }
    }
}
```

`value` is still in scope at the `if`, but nothing reads it again. Compiled code does not keep its object, so a collection between the two `get` calls can reclaim it:

```python
world = determino.World()
jvm = world.java("classes", "Weak", gc=True)
main = jvm.main.until("Weak.main:8")
for local in main.idle:              # locals that hold an object and are never read again
    main.forget(local)
print(len(jvm.would_clear()))           # what the next collection would clear
jvm.collect()
world.run()
print(jvm.console)
```

```text
1
null
```

`collect(keep=..., first=...)` runs a partial collection and chooses which references are told of first. Finalizers, cleaners, and reference queues see them in that order.
