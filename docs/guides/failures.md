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

The thread survives the error, and the place is lost.

Use `until_it_can_fail(...)` followed by `fail()` to inject a failure:

| Call | Failure injected by `fail()` |
|---|---|
| `until_it_can_fail("heap")` | `OutOfMemoryError` at the next new object |
| `until_it_can_fail("stack")` | `StackOverflowError` at the next call |
| `until_it_can_fail("start")` | `OutOfMemoryError: unable to create native thread` at the next `Thread.start` |
| `until_it_can_fail("system call")` | a system error you choose, such as `fail("ENOSPC")`: see [below](#fail-reads-writes-and-other-system-calls) |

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

Stop the thread in the second `save` call, before it writes, and make that write fail:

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

`possible_errors` lists the common errors for the call on the machine's system, most likely first. `fail` accepts these and other system errors. A call that fails has no effect, with one exception: `close` closes the file or socket before it reports the error, as Linux does.

To make a read or write transfer fewer bytes than the program asked for, use `short_io`. A correct program continues with the rest:

```python
world = determino.World()
jvm = world.java("classes", "Save")
main = jvm.main.until("Save.main:17").until(determino.text("write fd"))
main.short_io(1)
print(main.until(determino.text("write fd")).next_step)
```

```text
write fd 3 "wo"
```

From Java, the methods on `EmulatedThread` are `fail("ENOSPC")`, `possibleErrors()`, and `transferAtMost(1)`. In the debugger, `fail ENOSPC` fails the call the current thread is stopped before.

## Fail each file call in turn

`world.each_failed_syscall(outcome)` tests each place where the disk can fail. It runs the program once without a fault. Then, for each system call that changes a file, it runs a fresh copy of the world in which only that call fails. This `Report` class saves two pages of text:

```java
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public class Report {
    public static void main(String[] args) throws IOException {
        ByteBuffer text = ByteBuffer.wrap("x".repeat(6000).getBytes());
        try (FileChannel file = FileChannel.open(Path.of("/tmp/report"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            file.write(text);
            file.force(true);
        }
        System.out.println("saved");
    }
}
```

The `outcome` function runs the copy of the world it receives and returns what matters: here, whether the program reported that it saved the report, and the length of the file.

```python
def outcome(world):
    world.run()
    jvm, = world.machines
    return "saved" in jvm.console, len(jvm.read_file("/tmp/report") or b"")

world = determino.World()
jvm = world.java("classes", "Report")
print(world.each_failed_syscall(outcome))
print(world.each_failed_syscall(outcome, "disk_full"))
```

```text
failed 3 of 3 calls that change files, one per run, with ENOSPC; 3 differ from the baseline (True, 6000)
call 1, create /tmp/report at Report.main:10: (False, 0)
call 2, write 6000 bytes /tmp/report at Report.main:11: (False, 0)
call 3, sync /tmp/report at Report.main:12: (False, 6000)
failed 1 of 3 calls that change files, one per run, with the disk full from the call on; 1 differs from the baseline (True, 6000)
call 2, write 6000 bytes /tmp/report at Report.main:11: (True, 4096)
```

With an error, the program never prints `"saved"`. With `"disk_full"`, the disk fills up during the write. Linux then writes the pages that fit, returns their size, and reports the error only on the next write. `Report` ignores the return value of `write`, makes no other write, and so reports a truncated file as saved. Looping until the buffer is empty fixes this.

- `error` defaults to `"ENOSPC"`. You can name another error, such as `"EIO"` for a broken drive. Calls that commonly do not return that error are not failed.
- `only` selects calls: `only=lambda call: call.path.startswith("/data/")`.
- An exception in `outcome` counts as an outcome, so `outcome` can use assertions.
- `found.calls` lists the calls, and `found.different` contains the runs that differ from the baseline.

To stop before such a call yourself, use the point `"changes file /data/"`. `thread.file_syscall` then says what the call does.

For power cuts, `jvm.each_power_cut` works in the same way: see [cut the power before each file call](power-cuts.md#cut-the-power-before-each-file-call).

## Cut each read and write short in turn

`InputStream.read(buffer)` may return after reading only part of the bytes, and a `SocketChannel` may write only part of its buffer. With short messages on a fast network, this rarely happens. A program that ignores the return value passes its tests and fails later.

`Frames` reads messages of a length byte and a body:

```java
import java.io.*;
import java.net.*;

public class Frames {
    public static void main(String[] args) throws IOException {
        try (ServerSocket listener = new ServerSocket(7000); Socket socket = listener.accept()) {
            InputStream in = socket.getInputStream();
            for (int length; (length = in.read()) >= 0; ) {
                byte[] frame = new byte[length];
                in.read(frame);
                System.out.println(new String(frame));
            }
        }
    }
}
```

`world.each_short_io(outcome)` runs the program once as it is. Then, for each system call that reads or writes more than one byte, it runs a fresh copy of the world in which that single call transfers one byte:

```python
world = determino.World()
world.java("classes", "Frames")
world.run()
socket = world.connect_client(7000).socket
socket.write(b"\x05hello\x02ok")
socket.close()

def outcome(world):
    world.run()
    return [line.strip("\0") for line in world.machines[0].console.splitlines()]

print(world.each_short_io(outcome, only=lambda call: call.call == "read"))
```

```text
cut 2 of 4 reads and writes short, one per run, to 1 byte; 2 differ from the baseline ['hello', 'ok']
call 1, read of 5 bytes from 127.0.0.1:32768 at Frames.main:10: ['h', 'llo\x02ok']
call 3, read of 2 bytes from 127.0.0.1:32768 at Frames.main:10: ['hello', 'o', '']
```

After the short read, the program treats the second byte of the body as the length of the next message. `in.readNBytes(frame, 0, length)` or `DataInputStream.readFully` keeps reading until the body is complete.

- `count` sets how many bytes the short call transfers, by default 1.
- `only`, `found.calls`, and `found.different` work as for `each_failed_syscall`. Each call has `call` (`read` or `write`), `path` (a file or the other end of a connection), `size`, and `location`.
- To cut a single call short yourself, use `thread.short_io(count)`.

To divide what the program *receives*, whatever it reads, [split the request](played-server.md#split-a-request-at-every-byte).

## Shift the clock at each read in turn

The wall clock can jump: NTP corrects it, or somebody sets it. `world.each_clock_shift(seconds, outcome)` tests each place where the program reads the wall clock. It runs the program once without a change. Then, for each read, it runs a fresh copy of the world in which the clock is shifted just before that read. In this program, a lease lasts 30 seconds:

```java
public class Lease {
    static long until;
    static void take() { until = System.currentTimeMillis() + 30_000; }
    static boolean isMine() { return System.currentTimeMillis() < until; }
    public static void main(String[] args) throws Exception {
        take();
        Thread.sleep(1000);
        System.out.println(isMine() ? "mine" : "lost");
        long started = System.currentTimeMillis();
        Thread.sleep(1000);
        System.out.println(System.currentTimeMillis() - started < 0 ? "negative time" : "done");
    }
}
```

```python
def outcome(world):
    world.run()
    return world.machines[0].console.split("\n")[:2]

world = determino.World()
world.java("classes", "Lease")
print(world.each_clock_shift(40, outcome))
print(world.each_clock_shift(-3600, outcome))
```

```text
4 runs with the wall clock shifted by +40 s at one read each, 1 differs from the baseline ['mine', 'done']
  read 2, main at Lease.isMine:4: ['lost', 'done']
4 runs with the wall clock shifted by -3600 s at one read each, 1 differs from the baseline ['mine', 'done']
  read 4, main at Lease.main:11: ['mine', 'negative time']
```

- Every way to read the wall clock counts: `System.currentTimeMillis`, `Instant.now`, `new Date()`. `System.nanoTime`, `Thread.sleep`, and timeouts use the monotonic clock, which does not jump. A program that measures elapsed time with `System.nanoTime` is unaffected.
- The shift persists for the rest of the run. Call `machine.shift_clock(-60)` to shift the clock at a single point that you choose.
- `package="org.example"` targets only the reads made by that package. Reads that the JDK makes for itself are ignored.
- Return only what matters from `outcome`. If it contains a time or a log line with one, all runs differ.
- `when`, `show`, `shard`, and `on_run` work as for [`each_delayed_hit`](tests.md#delay-each-hit-of-a-point).

## List the faults that can happen now

`world.faults()` returns every fault that can be triggered at this moment. Each fault has the part of the world it belongs to (`network`, `call`, `thread`, `process`, or `machine`), a step for `world.step`, and a description. The thread in `Save` is stopped before its write again:

```python
world = determino.World()
jvm = world.java("classes", "Save")
jvm.main.until("Save.main:17").until(determino.text("write fd"))
for fault in world.faults():
    if fault.part in ("call", "machine"):
        print(fault.part, fault.step)
world.step("fail 0/0/0/ENOSPC")
world.run()
print(jvm.console, end="")
```

```text
call fail 0/0/0/ENOSPC
call fail 0/0/0/EIO
call fail 0/0/0/EFBIG
call short 0/0/0/1
machine power 0
No space left on device; kept: one
```

- Every listed fault was tried on a copy of the world, so `world.step(fault.step)` succeeds.
- Faults that need a place or an amount are not listed: a full disk (`disk-space`), a limit on open files (`open-files`), time and the clocks, and the disk steps `refuse`, `tear`, and `rot`.
- `world.partition([a, b], [c])` cuts every link between machines in different groups, and `world.heal()` mends every cut link: see [several machines](several-machines.md#cut-the-network).
- In Java, `world.faults()` returns a list of `Fault` records, and `world.partition(List.of(a, b), List.of(c))` and `world.heal()` do the same.
- In the debugger, [`faults`](debugger.md#inject-faults) prints the list and applies one of them. In the full-screen view, `F` opens the list.

## Fail a send when the send buffer is full

A non-blocking send fails with `EAGAIN` when the send buffer is full. A program usually meets this only under load, and must send the same data again later. `thread.fail("EAGAIN")` injects this error at the send you choose. A blocking socket waits instead, so `fail` rejects this error there. The `Metrics` class below tries to send every entry of its queue, and then removes as many entries as were sent, but always from the head of the queue:

```java
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

public class Metrics {
    public static void main(String[] args) throws Exception {
        var there = new InetSocketAddress(InetAddress.getLoopbackAddress(), 7000);
        try (DatagramChannel from = DatagramChannel.open(); DatagramChannel to = DatagramChannel.open().bind(there)) {
            from.configureBlocking(false);
            Deque<String> queue = new ArrayDeque<>(List.of("one", "two", "three"));
            while (!queue.isEmpty()) {
                int sent = 0;
                for (String next : List.copyOf(queue)) {
                    if (from.send(ByteBuffer.wrap(next.getBytes()), there) > 0) {
                        sent++;
                    }
                }
                for (int i = 0; i < sent; i++) {
                    queue.remove();
                }
            }
        }
    }
}
```

```python
world = determino.World()
world.observe()
world.java("classes", "Metrics")
sender = world.run(until=determino.text("send")).thread
sender.fail("EAGAIN")
world.run()
summary = world.network_summary()
print([d.data for d in summary.never_sent], [d.data for d in summary.resent])
```

```text
[b'one'] [b'three']
```

"one" failed and was never sent, and "three" was sent twice. `world.network_summary()` compares all data sent with all data received:

- For each direction of a connection, it counts the bytes written, read, in the receive buffer, in flight, and dropped because an end was closed or reset first.
- For datagrams, it lists those that failed and were never sent, those that were resent, and those that were sent but not received.
- `print(summary)` shows the full report. It covers sockets only: data that a program kept in its own queue and never wrote is not included.

## Find out which side of a connection is stuck

`print(*world.in_flight(), sep="\n")` lists what was sent and has not arrived. `print(world.sockets())` shows the buffers of each socket and the threads and selectors that use it. A line with `in receive buffer, no reader or selector` means that the program has unread data and nothing will read it. If both ends of a connection are `blocked in read`, each waits for the other to send. `print(world.stop_reason())` includes connections with data in a buffer or in flight.

## Limit the number of open files

`limit_open_files` sets how many files and sockets each process can have open, like `ulimit -n`. A program that does not close what it opens reaches the limit, and every later open fails. This `Listing` class forgets to close a directory stream:

```java
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class Listing {
    static long count(Path directory) throws IOException {
        return Files.list(directory).count();
    }

    public static void main(String[] args) throws IOException {
        for (int i = 1; i <= 100; i++) {
            try {
                count(Path.of("/tmp"));
            } catch (IOException e) {
                System.out.println("call " + i + ": " + e.getMessage());
                return;
            }
        }
        System.out.println("all listed");
    }
}
```

```python
import determino

world = determino.World()
listing = world.java("classes", "Listing")
listing.limit_open_files(64)
world.run()
print(listing.console, end="")
```

```text
call 31: /tmp: Too many open files
```

With the usual limit of 1024, the same leak appears only after some 500 calls. See [a limit on open files](../reference/emulated/files.md#a-limit-on-open-files) for what counts and what each system says. In Java, call `machine.limitOpenFiles(64)`, and in the debugger, use `open-files 64`.

## Slow down the disk

`set_disk_latency` sets how long each call that waits for the drive, such as `FileChannel.force`, takes. This `Journal` class holds a lock while it writes a line, and a second thread waits at most 200 milliseconds for that lock:

```java
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

public class Journal {
    static final ReentrantLock lock = new ReentrantLock();
    static final CountDownLatch writing = new CountDownLatch(1);

    static void append(String line) {
        lock.lock();
        writing.countDown();
        try (FileChannel file = FileChannel.open(Path.of("/tmp/journal"), StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            file.write(ByteBuffer.wrap((line + "\n").getBytes()));
            file.force(false);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            lock.unlock();
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread writer = new Thread(() -> append("order 1"));
        writer.start();
        writing.await();
        if (lock.tryLock(200, TimeUnit.MILLISECONDS)) {
            append("order 2");
            lock.unlock();
        } else {
            System.out.println("order 2 is lost: the journal is busy");
        }
        writer.join();
    }
}
```

```python
world = determino.World()
journal = world.java("classes", "Journal")
journal.set_disk_latency(0.5)
world.run()
print(journal.console, end="")
```

```text
order 2 is lost: the journal is busy
```

With no latency, both orders are written. To delay a single call instead, stop before it and use `thread.delay(seconds)`:

```python
world = determino.World()
journal = world.java("classes", "Journal")
writer = world.run(until=determino.text("sync fd")).thread
writer.delay(0.5)
world.run()
print(journal.console, end="")
```

```text
order 2 is lost: the journal is busy
```

`thread.delay` works for any system call, including reads and name lookups. In Java, use `machine.setDiskLatency(duration)` and `thread.delay(duration)`, and in the debugger, `disk-latency 0.5` and `delay 0.5`. See [time on the disk](../reference/emulated/files.md#time-on-the-disk).

On a disk with file system rules, `machine.limit_disk_bandwidth(1_000_000)` makes `force` take longer the more data waits to be written, and a small `force` wait for a large one that began before it. This shows what a checkpoint or a compaction does to the latency of a log on the same drive.

## Flip a bit on the drive

`flip_bit` changes one bit of a file on the machine's drive. No program wrote it, the kernel reports no error, and the next read returns the changed byte:

```python
jvm.flip_bit("/tmp/state", 0)
print(jvm.read_file("/tmp/state"))
```

```text
b'nne'
```

The state was `one`, and bit 0 of its first byte is flipped. The change survives a power failure. It is available on a disk without file system rules and on `disk="ext4"`: see [files](../reference/emulated/files.md#a-bit-that-flips-on-the-drive). In Java, call `machine.flipBit(path, byte, bit)`, and in the debugger, use `rot FILE BYTE [BIT]`.

For other failures of the outside world, see [power cuts](power-cuts.md), [networks between machines](several-machines.md), and [steps](../reference/points-and-steps.md#steps) such as `disk-space` for a full disk and `refuse` for a page that the drive cannot write.

## Run garbage collection between steps

With `gc=True`, the garbage collector can run between any two steps. Here is a `Weak` class:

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

`value` is still in scope at the `if`, but nothing reads it again. Compiled code does not keep its object, so a collection between the two `get` calls can reclaim it. In this script, `main` forgets its `dead_locals` before `collect()` runs:

```python
world = determino.World()
jvm = world.java("classes", "Weak", gc=True)
main = jvm.main.until("Weak.main:8")
for local in main.dead_locals:              # locals that hold an object and are never read again
    main.clear_local(local)
print(len(jvm.clearable_references()))           # what the next collection would clear
jvm.collect()
world.run()
print(jvm.console)
```

```text
1
null
```

For partial collections, `collect(keep=..., first=...)` runs a partial collection and chooses which references are told of first. Finalizers, cleaners, and reference queues see them in that order.

## Find what keeps a class loader

A program that loads plugins, or an application server, drops a class loader to unload its classes. One forgotten reference to any object of those classes keeps the loader and all of those classes. This program registers each plugin in two lists and clears only one:

```java
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

public class Plugins {
    /** Plugins' classes come from another loader each. */
    static class PluginLoader extends ClassLoader {
        PluginLoader() {
            super(Plugins.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals("Plugins$Clock")) {
                return super.loadClass(name, resolve);
            }
            try (var in = Plugins.class.getResourceAsStream(name + ".class")) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    public static class Clock implements Runnable {
        public void run() {
            System.out.println("tick");
        }
    }

    static final List<Runnable> plugins = new ArrayList<>();
    static final List<Runnable> atExit = new ArrayList<>();
    static WeakReference<ClassLoader> last;

    static void load() throws Exception {
        ClassLoader loader = new PluginLoader();
        Runnable plugin = (Runnable) loader.loadClass("Plugins$Clock").getConstructor().newInstance();
        plugins.add(plugin);
        atExit.add(plugin);
        last = new WeakReference<>(loader);
    }

    static void unload() {
        plugins.clear();
    }

    public static void main(String[] args) throws Exception {
        load();
        unload();
        System.gc();
        System.out.println(last.get() == null ? "unloaded" : "leaked");
    }
}
```

`gc_root_path` shows the shortest chain of references from outside the heap to an object, or an empty list if a collection can reclaim it:

```python
import re

world = determino.World()
jvm = world.java("classes", "Plugins", gc=True)
jvm.main.until("java.lang.System.gc")
loader = jvm.static_field("Plugins.last").referent
for line in jvm.gc_root_path(loader):
    print(re.sub("@[0-9]+", "", line))
```

```text
Plugins.atExit
java.util.ArrayList.elementData
java.lang.Object[][0]
Plugins$Clock of loader 1: its class
Plugins$PluginLoader
```

A static field holds a list, the list holds an object, and the object holds its class and so the loader. In Java and JavaScript, call `jvm.gcRootPath(object)`. In the debugger, enter `gcroot Plugins.last.referent`.

A test can collect and then check that nothing is left:

```python
jvm.collect()
print(jvm.static_field("Plugins.last").referent is None)
```

```text
False
```

A real JVM collects when it chooses, and `System.gc()` is only a request, so such a test on a real JVM has to retry and wait. Here, one `collect()` is enough.
