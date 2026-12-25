package probe.grid;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Exchanger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.Phaser;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

/**
 * Every wait there is against an interrupt that came before it, and one that comes during it: what the wait does, and
 * whether the thread is interrupted after it. A line for each cell.
 */
public final class Interrupts {
    interface Wait {
        Object run() throws Throwable;
    }

    /** Waits that an interrupt ends, and that nothing else would (or only a long time). */
    private static final Map<String, Wait> ENDED = new LinkedHashMap<>();
    /** Waits that go on in spite of it: each with what does end it. */
    private static final Map<String, Wait> GOES_ON = new LinkedHashMap<>();
    private static final Map<String, Runnable> END = new LinkedHashMap<>();
    private static StringBuilder out;

    private Interrupts() {}

    private static String told(Wait w) {
        String got;
        try {
            got = String.valueOf(w.run());
        } catch (Throwable e) {
            got = e.getClass().getName() + ": " + e.getMessage() + (e.getCause() == null ? "" : " by " + e.getCause());
        }
        return got + ", " + (Thread.currentThread().isInterrupted() ? "interrupted" : "not interrupted") + " after";
    }

    private static void goesOn(String name, Wait w, Runnable end) {
        GOES_ON.put(name, w);
        END.put(name, end);
    }

    private static void waits() throws Exception {
        Object o = new Object();
        ENDED.put("Object.wait", () -> {
            synchronized (o) {
                o.wait();
            }
            return "returned";
        });
        ENDED.put("Object.wait(ms)", () -> {
            synchronized (o) {
                o.wait(100_000);
            }
            return "returned";
        });
        ENDED.put("Object.wait(ms, ns)", () -> {
            synchronized (o) {
                o.wait(100_000, 5);
            }
            return "returned";
        });
        ENDED.put("Thread.sleep", () -> {
            Thread.sleep(100_000);
            return "returned";
        });
        ENDED.put("TimeUnit.sleep", () -> {
            TimeUnit.SECONDS.sleep(100);
            return "returned";
        });
        Thread self = new Thread(() -> LockSupport.park(new Object()) , "never ends");
        Thread forever = new Thread(() -> {
            while (true) {
                LockSupport.park();
            }
        });
        forever.setDaemon(true);
        forever.start();
        ENDED.put("Thread.join", () -> {
            forever.join();
            return self.getName();
        });
        ENDED.put("Thread.join(ms)", () -> {
            forever.join(100_000);
            return "returned";
        });
        ENDED.put("LockSupport.park", () -> {
            LockSupport.park();
            return "returned";
        });
        ENDED.put("LockSupport.parkNanos", () -> {
            LockSupport.parkNanos("blocker", 100_000_000_000L);
            return "returned";
        });
        ENDED.put("LockSupport.parkUntil", () -> {
            LockSupport.parkUntil(System.currentTimeMillis() + 100_000);
            return "returned";
        });
        ReentrantLock held = new ReentrantLock();
        ReentrantReadWriteLock heldWrite = new ReentrantReadWriteLock();
        StampedLock stamped = new StampedLock();
        Thread holder = new Thread(() -> {
            held.lock();
            heldWrite.writeLock().lock();
            stamped.writeLock();
            while (true) {
                LockSupport.park();
            }
        });
        holder.setDaemon(true);
        holder.start();
        while (!stamped.isWriteLocked()) {
            Thread.sleep(1);
        }
        ENDED.put("ReentrantLock.lockInterruptibly", () -> {
            held.lockInterruptibly();
            return "returned";
        });
        ENDED.put("ReentrantLock.tryLock(time)", () -> held.tryLock(100, TimeUnit.SECONDS));
        ENDED.put("ReadLock.lockInterruptibly", () -> {
            heldWrite.readLock().lockInterruptibly();
            return "returned";
        });
        ENDED.put("StampedLock.writeLockInterruptibly", stamped::writeLockInterruptibly);
        ENDED.put("StampedLock.tryReadLock(time)", () -> stamped.tryReadLock(100, TimeUnit.SECONDS));
        ReentrantLock free = new ReentrantLock();
        Condition never = free.newCondition();
        for (String how : new String[] {"await", "awaitNanos", "await(time)"}) {
            ENDED.put("Condition." + how, () -> {
                free.lock();
                try {
                    switch (how) {
                        case "await" -> never.await();
                        case "awaitNanos" -> never.awaitNanos(100_000_000_000L);
                        default -> never.await(100, TimeUnit.SECONDS);
                    }
                    return "returned";
                } finally {
                    if (!free.isHeldByCurrentThread()) {
                        out.append("the lock is not held after the wait\n");
                    }
                    free.unlock();
                }
            });
        }
        ENDED.put("CountDownLatch.await", () -> {
            new CountDownLatch(1).await();
            return "returned";
        });
        ENDED.put("CountDownLatch.await(time)", () -> new CountDownLatch(1).await(100, TimeUnit.SECONDS));
        ENDED.put("CyclicBarrier.await", () -> {
            CyclicBarrier b = new CyclicBarrier(2);
            try {
                return b.await();
            } finally {
                out.append("broken ").append(b.isBroken()).append('\n');
            }
        });
        ENDED.put("Phaser.awaitAdvanceInterruptibly", () -> new Phaser(1).awaitAdvanceInterruptibly(0));
        ENDED.put("Semaphore.acquire", () -> {
            new Semaphore(0).acquire();
            return "returned";
        });
        ENDED.put("Semaphore.tryAcquire(time)", () -> new Semaphore(0).tryAcquire(100, TimeUnit.SECONDS));
        ENDED.put("Exchanger.exchange", () -> new Exchanger<String>().exchange("x"));
        ENDED.put("ArrayBlockingQueue.take", () -> new ArrayBlockingQueue<String>(1).take());
        ENDED.put("ArrayBlockingQueue.put", () -> {
            ArrayBlockingQueue<String> q = new ArrayBlockingQueue<>(1);
            q.add("a");
            q.put("b");
            return "returned";
        });
        ENDED.put("LinkedBlockingQueue.poll(time)", () -> new LinkedBlockingQueue<String>().poll(100, TimeUnit.SECONDS));
        ENDED.put("LinkedBlockingDeque.takeLast", () -> new LinkedBlockingDeque<String>().takeLast());
        ENDED.put("PriorityBlockingQueue.take", () -> new PriorityBlockingQueue<String>().take());
        ENDED.put("DelayQueue.take", () -> new DelayQueue<>().take());
        ENDED.put("SynchronousQueue.put", () -> {
            new SynchronousQueue<String>().put("a");
            return "returned";
        });
        ENDED.put("SynchronousQueue.take, fair", () -> new SynchronousQueue<String>(true).take());
        ENDED.put("LinkedTransferQueue.transfer", () -> {
            new LinkedTransferQueue<String>().transfer("a");
            return "returned";
        });
        ENDED.put("FutureTask.get", () -> new FutureTask<>(() -> "x").get());
        ENDED.put("CompletableFuture.get", () -> new CompletableFuture<String>().get());
        ENDED.put("CompletableFuture.get(time)", () -> new CompletableFuture<String>().get(100, TimeUnit.SECONDS));
        ENDED.put("ForkJoinTask.get", () -> new ForkJoinTask<String>() {
            @Override
            public String getRawResult() {
                return null;
            }

            @Override
            protected void setRawResult(String value) {}

            @Override
            protected boolean exec() {
                return false;
            }
        }.get());
        ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
        ENDED.put("ExecutorService.awaitTermination", () -> pool.awaitTermination(100, TimeUnit.SECONDS));

        Semaphore none = new Semaphore(0);
        goesOn("Semaphore.acquireUninterruptibly", () -> {
            none.acquireUninterruptibly();
            return "returned";
        }, none::release);
        goesOn("Condition.awaitUninterruptibly", () -> {
            free.lock();
            try {
                never.awaitUninterruptibly();
                return "returned";
            } finally {
                free.unlock();
            }
        }, () -> {
            free.lock();
            never.signalAll();
            free.unlock();
        });
        CompletableFuture<String> later = new CompletableFuture<>();
        goesOn("CompletableFuture.join", later::join, () -> later.complete("done"));
        Phaser phaser = new Phaser(1);
        goesOn("Phaser.awaitAdvance", () -> phaser.awaitAdvance(0), phaser::arrive);
    }

    /** The outcome of a wait in a thread of its own that is interrupted while it waits. */
    private static String during(Wait w, Runnable end, boolean inChannel) throws Exception {
        AtomicReference<String> got = new AtomicReference<>();
        Thread t = new Thread(() -> got.set(told(w)));
        t.setDaemon(true);
        t.start();
        if (inChannel) {
            Thread.sleep(50); // a thread in the system's own wait counts as running; come too early, the interrupt does the same
        } else {
            waitsNow(t);
        }
        t.interrupt();
        if (end != null) {
            Thread.sleep(5);
            waitsNow(t);
            end.run();
        }
        t.join();
        return got.get();
    }

    private static void waitsNow(Thread t) throws InterruptedException {
        while (t.getState() != Thread.State.WAITING && t.getState() != Thread.State.TIMED_WAITING) {
            Thread.sleep(1);
        }
    }

    private static void cell(String name, String got) {
        out.append(name).append(" = ").append(got).append('\n');
    }

    public static Object run(String part) throws Throwable {
        out = new StringBuilder();
        ENDED.clear();
        GOES_ON.clear();
        switch (part) {
            case "waits" -> {
                waits();
                for (Map.Entry<String, Wait> w : ENDED.entrySet()) {
                    Thread.currentThread().interrupt();
                    cell(w.getKey() + ", interrupted before", told(w.getValue()));
                    Thread.interrupted();
                    cell(w.getKey() + ", interrupted during", during(w.getValue(), null, false));
                }
                for (Map.Entry<String, Wait> w : GOES_ON.entrySet()) {
                    cell(w.getKey() + ", interrupted during", during(w.getValue(), END.get(w.getKey()), false));
                }
            }
            case "status" -> status();
            case "channels" -> channels();
            default -> throw new IllegalArgumentException(part);
        }
        return out.toString();
    }

    private static void status() throws Exception {
        Thread me = Thread.currentThread();
        cell("not interrupted", me.isInterrupted() + " " + Thread.interrupted());
        me.interrupt();
        cell("isInterrupted keeps it", me.isInterrupted() + " " + me.isInterrupted());
        cell("interrupted clears it", Thread.interrupted() + " " + Thread.interrupted());
        Thread t = new Thread(() -> out.append("in the thread: ").append(Thread.currentThread().isInterrupted()).append('\n'));
        t.interrupt();
        cell("before its start", t.isInterrupted() + " " + t.getState());
        t.start();
        t.join();
        cell("after its end", t.isInterrupted() + "");
        t.interrupt();
        cell("interrupted after its end", t.isInterrupted() + "");

        me.interrupt();
        cell("wait without the monitor", told(() -> {
            new Object().wait();
            return null;
        }));
        cell("wait of less than nothing", told(() -> {
            synchronized (t) {
                t.wait(-1);
            }
            return null;
        }));
        cell("sleep of less than nothing", told(() -> {
            Thread.sleep(-1);
            return null;
        }));
        cell("sleep of nothing", told(() -> {
            Thread.sleep(0);
            return null;
        }));
        me.interrupt();
        cell("yield", told(() -> {
            Thread.yield();
            Thread.onSpinWait();
            return null;
        }));
        cell("parkNanos of nothing", told(() -> {
            LockSupport.parkNanos(0);
            LockSupport.parkNanos(-5);
            return null;
        }));
        cell("two parks", told(() -> {
            LockSupport.park();
            LockSupport.park();
            return null;
        }));
        cell("join of an ended thread", told(() -> {
            t.join();
            return null;
        }));
        me.interrupt();
        cell("join of a thread not started", told(() -> {
            new Thread(() -> {}).join();
            return null;
        }));
        me.interrupt();
        cell("sleepless waits that needn't wait", told(() -> {
            new CountDownLatch(0).await();
            return null;
        }));
        me.interrupt();
        cell("lock.lock", told(() -> {
            ReentrantLock l = new ReentrantLock();
            l.lock();
            l.unlock();
            return "locked";
        }));
        cell("tryLock", told(() -> new ReentrantLock().tryLock()));
        cell("tryLock(time) of a free lock", told(() -> new ReentrantLock().tryLock(1, TimeUnit.SECONDS)));
        me.interrupt();
        cell("offer(time) with room", told(() -> new ArrayBlockingQueue<String>(1).offer("a", 1, TimeUnit.SECONDS)));
        me.interrupt();
        cell("LinkedTransferQueue.put", told(() -> {
            new LinkedTransferQueue<String>().put("a");
            return null;
        }));
        FutureTask<String> done = new FutureTask<>(() -> "x");
        done.run();
        cell("get of a done future", told(done::get));
        cell("get of a done CompletableFuture", told(() -> CompletableFuture.completedFuture("y").get()));
        Thread.interrupted();

        // An interrupt in a wait is told only once the monitor is had again.
        Object lock = new Object();
        StringBuilder order = new StringBuilder();
        Thread w = new Thread(() -> {
            synchronized (lock) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    order.append("told;");
                }
            }
        });
        w.start();
        waitsNow(w);
        synchronized (lock) {
            w.interrupt();
            while (w.getState() != Thread.State.BLOCKED) {
                Thread.sleep(1);
            }
            order.append("still holding;").append(w.isInterrupted()).append(';');
        }
        w.join();
        cell("wants the monitor back", order.toString());

        // Notified first and then interrupted, while the notifier still holds the monitor: the wait returns, and the interrupt stays.
        for (boolean notifyFirst : new boolean[] {true, false}) {
            AtomicReference<String> got = new AtomicReference<>();
            Thread n = new Thread(() -> got.set(told(() -> {
                synchronized (lock) {
                    lock.wait();
                }
                return "returned";
            })));
            n.start();
            waitsNow(n);
            if (notifyFirst) {
                synchronized (lock) {
                    lock.notify();
                    n.interrupt();
                }
                n.join();
                cell("notified, then interrupted", got.get());
            } else {
                n.interrupt();
                n.join();
                synchronized (lock) {
                    lock.notify();
                }
                cell("interrupted, then notified", got.get());
            }
        }

        // One interrupted while it waits to enter goes on waiting, and is interrupted after.
        AtomicReference<String> entered = new AtomicReference<>();
        Thread e = new Thread(() -> entered.set(told(() -> {
            synchronized (lock) {
                return "entered";
            }
        })));
        synchronized (lock) {
            e.start();
            while (e.getState() != Thread.State.BLOCKED) {
                Thread.sleep(1);
            }
            e.interrupt();
            Thread.sleep(3);
            cell("blocked at a monitor", e.getState() + " " + e.isInterrupted());
        }
        e.join();
        cell("entered", entered.get());

        ExecutorService pool = Executors.newFixedThreadPool(1);
        CountDownLatch runs = new CountDownLatch(1);
        AtomicReference<String> task = new AtomicReference<>();
        Future<?> f = pool.submit(() -> {
            runs.countDown();
            task.set(told(() -> {
                Thread.sleep(100_000);
                return "slept";
            }));
        });
        runs.await();
        cell("cancel(true)", f.cancel(true) + " " + f.isCancelled());
        cell("get of a cancelled one", told(f::get));
        cell("the pool's next task", pool.submit(() -> Thread.currentThread().isInterrupted()).get() + " " + task.get());
        CountDownLatch again = new CountDownLatch(1);
        Future<String> g = pool.submit(() -> {
            again.countDown();
            return told(() -> {
                Thread.sleep(100_000);
                return "slept";
            });
        });
        again.await();
        cell("shutdownNow", pool.shutdownNow().size() + " " + g.get() + " " + pool.awaitTermination(100, TimeUnit.SECONDS));
    }

    /**
     * A waiting thread is interrupted, and another takes the monitor before it: it is told of the interrupt all the
     * same, once it has the monitor. One answer, whatever the order.
     */
    public static Object interruptedAndPastByAnother() throws Exception {
        Object lock = new Object();
        AtomicReference<String> got = new AtomicReference<>();
        Thread w = new Thread(() -> got.set(told(() -> {
            synchronized (lock) {
                lock.wait();
            }
            return "returned";
        })));
        w.start();
        w.interrupt();
        synchronized (lock) {
            lock.hashCode();
        }
        w.join();
        return got.get();
    }

    /** The thread that is joined interrupts the joiner, and ends: a join that comes after its end has nothing to wait for. */
    public static Object interruptedByTheJoined() {
        Thread main = Thread.currentThread();
        Thread t = new Thread(main::interrupt);
        t.start();
        String join = told(() -> {
            t.join();
            return "returned";
        });
        return join + ", " + (t.isAlive() ? "alive" : "ended");
    }

    /** What a call says that is waiting in the system when another thread closes what it waits on. */
    private static String closedDuring(Wait w, java.io.Closeable c) throws Exception {
        AtomicReference<String> got = new AtomicReference<>();
        Thread t = new Thread(() -> got.set(told(w)));
        t.setDaemon(true);
        t.start();
        Thread.sleep(50);
        c.close();
        t.join();
        return got.get();
    }

    /** Channels that an interrupt closes. */
    private static void channels() throws Exception {
        Path p = Files.createTempFile("interrupts", null);
        Files.writeString(p, "text");
        for (String what : new String[] {"read", "write", "size", "position", "force"}) {
            try (FileChannel c = FileChannel.open(p, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                Thread.currentThread().interrupt();
                cell("FileChannel." + what, told(() -> switch (what) {
                    case "read" -> c.read(ByteBuffer.allocate(2));
                    case "write" -> c.write(ByteBuffer.wrap(new byte[] {'t'}));
                    case "size" -> c.size();
                    case "position" -> c.position();
                    default -> {
                        c.force(true);
                        yield null;
                    }
                }) + " open " + c.isOpen());
                Thread.interrupted();
            }
        }
        Files.delete(p);
        ServerSocketChannel server = ServerSocketChannel.open().bind(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0));
        SocketChannel near = SocketChannel.open(server.getLocalAddress());
        SocketChannel far = server.accept();
        cell("SocketChannel.read, interrupted during", during(() -> near.read(ByteBuffer.allocate(1)), null, true) + " open " + near.isOpen());
        cell("the other end", told(() -> far.read(ByteBuffer.allocate(1))));
        cell("accept, interrupted during", during(server::accept, null, true) + " open " + server.isOpen());
        // The older sockets are not interruptible, but a close wakes who waits.
        java.net.ServerSocket old = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress());
        java.net.Socket a = new java.net.Socket(old.getInetAddress(), old.getLocalPort());
        java.net.Socket b = old.accept();
        cell("Socket.read, closed during", closedDuring(() -> a.getInputStream().read(), a));
        cell("the other end of it", told(() -> b.getInputStream().read()));
        cell("ServerSocket.accept, closed during", closedDuring(old::accept, old));
    }
}
