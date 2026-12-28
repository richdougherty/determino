# Let things fail

A call can overflow the stack, a new object may find no room, a thread may not start. On a real JVM these come at some moment that you can't choose. Here you choose it.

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

Stop the thread after it has taken its place, go on to the next new object, and let that fail:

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

The error was survived, and the place is gone for good.

| | then `fail()` gives |
|---|---|
| `until_it_can_fail("heap")` | `OutOfMemoryError` at the next new object |
| `until_it_can_fail("stack")` | `StackOverflowError` at the next call |
| `until_it_can_fail("start")` | `OutOfMemoryError: unable to create native thread` at the next `Thread.start` |

`until("new Node")` stops at the making of one kind of object. To run out of heap in earnest, give the machine a limit in bytes: `world.java(..., heap=8_000_000)`. A thread's stack ends by itself, about where that of a real JVM's interpreter does: [Running out of stack and memory](../reference/emulated/jvm.md#running-out-of-stack-and-memory).

## The collector, at the worst moment

With `gc=True` the garbage collector can come between any two steps.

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

`value` is still in scope at the `if`, but nothing reads it any more. Compiled code then doesn't keep its object, so a collection between the two calls of `get` can take it:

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

`collect(keep=..., first=...)` makes a partial collection, and chooses which references are told of first. Finalizers, cleaners and reference queues see them in that order.
