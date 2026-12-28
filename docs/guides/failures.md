# Trigger failures and garbage collection

On a real JVM, stack overflows, out-of-memory errors, failed thread starts, and garbage collection happen at moments you cannot choose. This page shows how to trigger these failures and collections at chosen steps in your program.

## Fail allocations, calls, and thread starts

This `Pool` class counts available places with a `Semaphore`:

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

Stop the `first` thread after it acquires a place, advance to the next new object, and make it fail:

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

The thread survives the error, and the place is gone for good.

Use `until_it_can_fail(...)` followed by `fail()` to inject a failure:

| Call | Failure injected by `fail()` |
|---|---|
| `until_it_can_fail("heap")` | `OutOfMemoryError` at the next new object |
| `until_it_can_fail("stack")` | `StackOverflowError` at the next call |
| `until_it_can_fail("start")` | `OutOfMemoryError: unable to create native thread` at the next `Thread.start` |

To stop at the creation of one kind of object, use `until("new Node")`.

To let the JVM really run out of heap, set a limit in bytes with `world.java(..., heap=8_000_000)`. A thread's stack ends on its own, about where a real JVM's interpreter does: [Running out of stack and memory](../reference/emulated/jvm.md#running-out-of-stack-and-memory).

## Run garbage collection between steps

With `gc=True`, the garbage collector can run between any two steps in this `Weak` class:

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

`value` is still in scope at the `if`, but nothing reads it again. Compiled code does not keep its object, so a collection between the two `get` calls can reclaim it. In this script, `main` forgets its `idle_locals` before `collect()` runs:

```python
world = determino.World()
jvm = world.java("classes", "Weak", gc=True)
main = jvm.main.until("Weak.main:8")
for local in main.idle_locals:              # locals that hold an object and are never read again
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

For partial collections, `collect(keep=..., first=...)` runs a partial collection and chooses which references are told of first. Finalizers, cleaners, and reference queues see them in that order.
