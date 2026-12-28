# Trigger failures and garbage collection

On a real JVM, stack overflows, out-of-memory errors, failed thread starts, I/O errors, and garbage collection happen at moments you cannot choose. This page shows how to trigger these failures and collections at chosen steps in your program.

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
| `until_it_can_fail("system call")` | an error of the system you choose, such as `fail("ENOSPC")`: see [below](#fail-reads-writes-and-other-system-calls) |

To stop at the creation of one kind of object, use `until("new Node")`.

To let the JVM really run out of heap, set a limit in bytes with `world.java(..., heap=8_000_000)`. A thread's stack ends on its own, about where a real JVM's interpreter does: [Running out of stack and memory](../reference/emulated/jvm.md#running-out-of-stack-and-memory).

## Fail reads, writes, and other system calls

This `Save` class writes its new state to a second file and then moves it over the old one:

```java
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public class Save {
    static void save(Path file, String text) throws IOException {
        Path next = Path.of(file + ".new");
        Files.writeString(next, text);
        Files.move(next, file, StandardCopyOption.ATOMIC_MOVE);
    }

    public static void main(String[] args) throws IOException {
        Path file = Path.of("/tmp/state");
        save(file, "one");
        try {
            save(file, "two");
        } catch (IOException e) {
            System.out.println(e.getMessage() + "; kept: " + Files.readString(file));
        }
    }
}
```

Stop the thread in the second `save`, before it writes, and make that write fail:

```python
world = determino.World()
jvm = world.java("classes", "Save")
main = jvm.main.until("Save.main:17").until(determino.text("write fd"))
print(main.next_step)
print(main.possible_errors)
main.fail("ENOSPC")
world.run()
print(jvm.console, end="")
print(sorted(f.rpartition("/")[2] for f in jvm.files if "/tmp/state" in f))
```

```text
write fd 3 "two"
['ENOSPC', 'EIO', 'EFBIG']
No space left on device; kept: one
['state', 'state.new']
```

The old state is safe, but `Save.save` leaves a file behind.

`possible_errors` lists what the call commonly fails with on the system of the machine, the most likely first. `fail` accepts these and other errors of the system. A call that fails has no effect, with one exception: `close` closes the file or socket before it reports the error, as Linux does.

To make a read or write transfer fewer bytes than the program asked for, use `short`. A correct program continues with the rest:

```python
world = determino.World()
jvm = world.java("classes", "Save")
main = jvm.main.until("Save.main:17").until(determino.text("write fd"))
main.short(1)
print(main.until(determino.text("write fd")).next_step)
```

```text
write fd 3 "wo"
```

From Java, the methods of `EmulatedThread` are `fail("ENOSPC")`, `possibleErrors()`, and `transferAtMost(1)`. In the debugger, `fail ENOSPC` fails the call the current thread stands before.

For other failures of the outside world, see [power cuts](power-cuts.md), [networks between machines](several-machines.md), and [steps](../reference/points-and-steps.md#steps) such as `room` for a full disk and `refuse` for a page that the drive cannot write.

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
