# Check off-heap memory

A program can allocate memory outside the heap: with `Unsafe.allocateMemory`, with `ByteBuffer.allocateDirect`, with an `Arena`, or by mapping a file. The JVM does not protect that memory. An access through a stale or wrong address reads or overwrites whatever is there, and the program may only fail much later, or not at all.

In the world, such an access stops the run at once and names the thread, the line, and the block.

## Find a use after free

This `Page` class reads an address from a field, and `close` frees it without waiting for readers:

```java
import java.lang.reflect.Field;
import sun.misc.Unsafe;

public class Page {
    static final Unsafe UNSAFE = unsafe();
    static long address = UNSAFE.allocateMemory(64);

    static long first() {
        long at = address;
        if (at == 0) {
            return -1;
        }
        return UNSAFE.getLong(at);
    }

    static void close() {
        long at = address;
        address = 0;
        UNSAFE.freeMemory(at);
    }

    public static void main(String[] args) throws Exception {
        UNSAFE.putLong(address, 7);
        Thread reader = new Thread(() -> System.out.println("read " + first()), "reader");
        reader.start();
        close();
        long other = UNSAFE.allocateMemory(64);
        UNSAFE.putLong(other, 1234);
        reader.join();
    }

    static Unsafe unsafe() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
```

A plain run shows nothing wrong, as the reader usually finishes first or finds 0. The script stops the reader between the check and the access, and lets `main` free the block:

```python
import determino


def at_the_access():
    world = determino.World()
    jvm = world.java("classes", "Page")
    world.run(until="Page.close", hold="reader*")
    [reader] = [t for t in jvm.threads if t.name == "reader"]
    reader.until("Page.first:13")
    return world, jvm


world, jvm = at_the_access()
try:
    world.run()
except determino.NativeMemoryError as e:
    print(e)
```

```text
native memory error: use after free: load of 8 bytes at 455256, offset 0 in the block of 64 bytes at 455256
  by thread reader
    at Page.first(Page.java:13)
    at Page.lambda$main$0(Page.java:24)
    at java.lang.Thread.run(Thread.java:1583)
  allocated by thread main
    at Page.<clinit>(Page.java:6)
  freed by thread main
    at Page.close(Page.java:19)
    at Page.main(Page.java:26)
```

These errors stop the run, for memory from every source named above:

| Error | |
|---|---|
| `use after free` | an access to a block that was freed |
| `out of bounds` | an access that begins or ends outside every block, or an access of `Unsafe` outside the array or object that it names |
| `double free` | freeing a block that was already freed |
| `invalid free` | freeing an address that is not the beginning of a block |
| `use after unmap` | an access to a mapped file after its mapping was removed |
| `uninitialized read` | reading bytes that were never written. This check is [off by default](#find-reads-of-uninitialized-memory) |

The last 4,096 freed blocks stay known, so a use of one names who freed it. A block that was freed before those is forgotten at the next garbage collection, so that a long run keeps no more of them; an access to it is reported as `out of bounds`, in no block. Its address is still not given to another block.

The check covers `Unsafe`, buffers, memory segments, checksums, and system calls that read or write a direct buffer. `ByteBuffer` and `MemorySegment` check their own bounds first and throw exceptions as usual.

## Show what the program reads instead

On a real JVM, an allocator soon gives a freed address to someone else. `reuse_addresses=True` does so here: an allocation gets the block of about the same size that was freed last, with its old contents.

```python
world, jvm = at_the_access()
jvm.check_native_memory(reuse_addresses=True)
world.run()
print(jvm.console, end="")
```

```text
read 1234
```

The reader now returns data that belongs to another owner. This is not reported as an error, because the address is valid again. Use it to show the consequence, and the default to find the cause.

## Continue after an error

With `on_error="report"`, the run continues and the errors are collected:

```python
world, jvm = at_the_access()
jvm.check_native_memory(on_error="report")
world.run()
print(jvm.console, end="")
for error in jvm.native_memory_errors:
    print(error.error, "by", error.site.thread, "in", error.site.calls[0])
```

```text
read 7
use after free by reader in Page.first(Page.java:13)
```

An access to a freed block then uses its old contents, and a wrong free does nothing. An access outside every block, or to an unmapped address, still stops the run: the program cannot continue in a defined way.

Each error has the address, the size, the thread with its calls, and the block with the places where it was allocated and freed. `print(error)` prints the message that a stopped run has. An access that a loop repeats is one error, whose `count` says how often it occurred.

## Find reads of uninitialized memory

`Unsafe.allocateMemory` returns memory with arbitrary contents. In the world it is all zeros, which can hide a missing initialization. With `uninitialized_reads=True`, reading a byte that was never written since its allocation is an error, for blocks allocated from then on:

```java
public class Header {
    public static void main(String[] args) {
        long at = Page.UNSAFE.allocateMemory(16);
        Page.UNSAFE.putInt(at, 1);
        System.out.println(Page.UNSAFE.getLong(at));
    }
}
```

```python
world = determino.World()
jvm = world.java("classes", "Header")
jvm.check_native_memory(uninitialized_reads=True)
try:
    world.run()
except determino.NativeMemoryError as e:
    print(str(e).splitlines()[0])
```

```text
native memory error: uninitialized read: load of 8 bytes at 455464, offset 0 in the block of 16 bytes at 455464
```

`Unsafe.copyMemory` from one block to another copies uninitialized bytes as uninitialized, without an error. `ByteBuffer.allocateDirect` and arenas fill their memory with zeros first, so their bytes count as written. The JDK's `WatchService` wakes its own thread by sending one byte that it never wrote. This is harmless, but it is reported as well; use `on_error="report"` for a program that watches directories.

## List blocks and stop at them

`jvm.native_blocks` lists the live blocks, and three points stop a thread at a block:

```python
world = determino.World()
jvm = world.java("classes", "Page")
world.run(until="Page.main")
[block] = [b for b in jvm.native_blocks if b.size == 64]
print(block.size, "bytes, allocated in", block.allocated.calls[0])
world.run(until=determino.frees_memory(block.address))
[main] = [t for t in jvm.threads if t.name == "main"]
print(main.calls[3])
```

```text
64 bytes, allocated in Page.<clinit>(Page.java:6)
Page.close:19
```

| Point | |
|---|---|
| `determino.allocates_memory(64)` | before an allocation of 64 bytes, or of any size |
| `determino.frees_memory(block.address)` | before this block is freed, or any block |
| `determino.uses_memory(block.address)` | before an access that touches this block, or any block |

A block that is still listed when the program is done with it is a leak: compare the lists from two moments. `print(jvm.look("native"))` shows the blocks and the errors as text.

In Java, use `machine.checkNativeMemory(goesOn, reuseAddresses, uninitializedReads)`, `machine.nativeBlocks()`, `Point.freesMemory(address)`, and catch `NativeMemoryException`. In JavaScript, use `machine.checkNativeMemory({ onError: "report" })`, `machine.nativeBlocks`, and `machine.nativeMemoryErrors`. In the debugger, use `native-memory report reuse uninitialized`, `info native`, and `break frees memory`.

## Free memory while a method still uses it

An object can own a block that its `Cleaner` or finalizer frees. If a method reads the address from a field and then no longer uses the object, the garbage collector can collect the object while the method is still running, and the block is freed under it. `Reference.reachabilityFence(this)` at the end of the method prevents this. This `Owner` class forgets it:

```java
import java.lang.ref.Cleaner;

public class Owner {
    static final Cleaner CLEANER = Cleaner.create();
    final long address = Page.UNSAFE.allocateMemory(64);

    Owner() {
        long at = address;
        Page.UNSAFE.putLong(at, 7);
        CLEANER.register(this, () -> Page.UNSAFE.freeMemory(at));
    }

    long sum() {
        long at = address;
        long sum = 0;
        int i = 0;
        do {
            sum += Page.UNSAFE.getLong(at + 8 * i);
        } while (++i < 8);
        return sum;
    }

    public static void main(String[] args) {
        System.out.println(new Owner().sum());
    }
}
```

The point `dead_local("Owner")` stops the thread where it has an `Owner` only in a local variable that nothing reads again, and where a real JVM could collect. The script then releases the variable, collects, and lets the cleaner run. `seconds=1` ends that run, because the cleaner's thread waits by the clock for more to do:

```python
world = determino.World()
jvm = world.java("classes", "Owner", gc=True)
main = jvm.main.until("Owner.sum")
main.until(determino.dead_local("Owner"))
for local in main.dead_locals:
    print(local.name, "in", local.method, "at a safepoint:", local.safepoint)
    main.clear_local(local)
jvm.flush_stores()
jvm.collect()
world.run(hold=main, seconds=1)
try:
    world.run()
except determino.NativeMemoryError as e:
    print(str(e).splitlines()[0])
```

On JDK 21, this prints:

```text
args in Owner.main([Ljava/lang/String;)V at a safepoint: loop back edge
this in Owner.sum()J at a safepoint: loop back edge
native memory error: use after free: load of 8 bytes at 458520, offset 8 in the block of 64 bytes at 458512
```

On JDK 25, `Unsafe.getLong` first checks whether it is allowed, so there is a safepoint before the first load.

`local.safepoint` follows the rules of the JVM in use:

- **HotSpot** releases such a variable only in compiled code. The interpreter keeps it until the method returns or the variable is overwritten. Compiled code can stop for a collection at a call that is not inlined, at the back edge of a loop, at a return, at an allocation, when it enters a monitor, and when it falls back to the interpreter (`uncommon trap`, in code compiled by C2). There is no safepoint between other instructions. `return UNSAFE.getLong(address)` is therefore safe: nothing can stop the thread between reading the field and reading the memory.
- **OpenJ9** releases such a variable in the interpreter as well. It can stop at the start of each called method, at a loop's back edge, at an allocation, and when it enters a monitor. `UNSAFE.getLong(address)` calls a Java method of `sun.misc.Unsafe`, so an object can be collected there. A collection in the world ignores these variables without `clear_local`.

If `local.safepoint` is None, a real JVM cannot collect at that step. If the point is never reached, no step of this run lets it.

See [memory outside the heap](../reference/emulated/jvm.md#memory-outside-the-heap) for what is exact and what is simpler.
