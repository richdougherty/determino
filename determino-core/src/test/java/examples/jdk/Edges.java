package examples.jdk;

import java.time.Duration;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Exchanger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.Phaser;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

/**
 * What the JDK's threads, monitors, locks, queues and futures say at their edges. Each program says a line for each
 * thing it tries, the same in every run on a JVM.
 */
public final class Edges {
    private Edges() {}

    private interface Try {
        Object run() throws Throwable;
    }

    /** The lines so far. */
    private static final class Said {
        private final StringBuffer lines = new StringBuffer();

        void line(String what, Object result) {
            lines.append(what).append(": ").append(result).append('\n');
        }

        /** What a call gives, or throws. */
        void of(String what, Try call) {
            line(what, result(call));
        }

        /** The same, with an interrupt pending; and whether it still is. */
        void interrupted(String what, Try call) {
            Thread.currentThread().interrupt();
            Object result = result(call);
            line(what, result + ", interrupted " + Thread.interrupted());
        }

        private static Object result(Try call) {
            try {
                return call.run();
            } catch (Throwable e) {
                // An executor's message has a hash in it.
                return e.getClass().getSimpleName()
                        + (e.getMessage() == null || e.getMessage().contains("@") ? "" : " " + e.getMessage());
            }
        }

        @Override
        public String toString() {
            return lines.toString();
        }
    }

    private static Thread ended() throws InterruptedException {
        Thread t = new Thread(() -> {});
        t.start();
        t.join();
        return t;
    }

    private static void until(Thread t, Thread.State state) throws InterruptedException {
        while (t.getState() != state) {
            Thread.sleep(1);
        }
    }

    /** Sleeps, waits and monitors, with an interrupt pending. */
    public static String waits() {
        Said said = new Said();
        Object o = new Object();
        said.interrupted("sleep(0)", () -> {
            Thread.sleep(0);
            return "slept";
        });
        said.interrupted("sleep(a negative duration)", () -> {
            Thread.sleep(Duration.ofSeconds(-1));
            return "slept";
        });
        said.of("sleep(-1)", () -> {
            Thread.sleep(-1);
            return "slept";
        });
        said.interrupted("wait(1)", () -> {
            synchronized (o) {
                o.wait(1);
            }
            return "waited";
        });
        said.interrupted("wait(1) without the monitor", () -> {
            o.wait(1);
            return "waited";
        });
        said.of("wait(-1)", () -> {
            synchronized (o) {
                o.wait(-1);
            }
            return "waited";
        });
        said.of("notify without the monitor", () -> {
            o.notify();
            return "notified";
        });
        return said.toString();
    }

    /** A platform thread and a virtual one, interrupted as they sleep. */
    public static String sleeps() throws InterruptedException {
        Said said = new Said();
        Runnable sleep = () -> said.of("interrupted in its sleep", () -> {
            Thread.sleep(100_000);
            return "slept";
        });
        for (Thread sleeps : List.of(Thread.ofPlatform().unstarted(sleep), Thread.ofVirtual().unstarted(sleep))) {
            sleeps.start();
            until(sleeps, Thread.State.TIMED_WAITING);
            sleeps.interrupt();
            sleeps.join();
        }
        return said.toString();
    }

    /** Locks and semaphores, with an interrupt pending or not. */
    public static String locks() {
        Said said = new Said();
        ReentrantLock lock = new ReentrantLock();
        Condition condition = lock.newCondition();
        said.of("unlock, not locked", () -> {
            lock.unlock();
            return "unlocked";
        });
        said.of("signal, not locked", () -> {
            condition.signal();
            return "signalled";
        });
        said.interrupted("lock", () -> {
            lock.lock();
            lock.unlock();
            return "locked";
        });
        said.interrupted("lockInterruptibly", () -> {
            lock.lockInterruptibly();
            return "locked";
        });
        said.interrupted("tryLock", lock::tryLock);
        said.interrupted("tryLock(1 s), held by itself", () -> lock.tryLock(1, TimeUnit.SECONDS));
        said.interrupted("tryLock(0 s)", () -> lock.tryLock(0, TimeUnit.SECONDS));
        said.interrupted("await(1 ms)", () -> condition.await(1, TimeUnit.MILLISECONDS));
        said.interrupted("awaitNanos(-5)", () -> condition.awaitNanos(-5) <= 0);
        said.line("holds", lock.getHoldCount());

        Semaphore semaphore = new Semaphore(-1);
        semaphore.release(3);
        said.interrupted("acquire", () -> {
            semaphore.acquire();
            return "acquired";
        });
        said.interrupted("tryAcquire", semaphore::tryAcquire);
        said.interrupted("tryAcquire(1 s)", () -> semaphore.tryAcquire(1, TimeUnit.SECONDS));
        said.of("release(-1)", () -> {
            semaphore.release(-1);
            return "released";
        });
        said.line("permits", semaphore.drainPermits());

        ReentrantReadWriteLock both = new ReentrantReadWriteLock();
        said.of("unlock for reading, not locked", () -> {
            both.readLock().unlock();
            return "unlocked";
        });
        both.readLock().lock();
        said.of("write, reading", both.writeLock()::tryLock);
        both.readLock().unlock();
        both.writeLock().lock();
        said.of("read, writing", both.readLock()::tryLock);
        said.of("a condition of the read lock", () -> both.readLock().newCondition());

        StampedLock stamped = new StampedLock();
        long optimistic = stamped.tryOptimisticRead();
        long writes = stamped.writeLock();
        said.line("validate, writing", stamped.validate(optimistic));
        said.of("read, writing", stamped::tryReadLock);
        stamped.unlockWrite(writes);
        said.of("unlock twice", () -> {
            stamped.unlockWrite(writes);
            return "unlocked";
        });
        said.interrupted("readLockInterruptibly", stamped::readLockInterruptibly);
        said.interrupted("tryWriteLock(1 s)", () -> stamped.tryWriteLock(1, TimeUnit.SECONDS));
        return said.toString();
    }

    /** Latches, barriers, phasers and exchangers. */
    public static String meetings() {
        Said said = new Said();
        CountDownLatch open = new CountDownLatch(0);
        CountDownLatch shut = new CountDownLatch(1);
        said.interrupted("an open latch", () -> {
            open.await();
            return "passed";
        });
        said.interrupted("an open latch, 1 s", () -> open.await(1, TimeUnit.SECONDS));
        said.interrupted("a shut latch, 1 ms", () -> shut.await(1, TimeUnit.MILLISECONDS));
        CyclicBarrier two = new CyclicBarrier(2);
        said.interrupted("a barrier of two", two::await);
        said.of("that barrier, broken", two::await);
        said.interrupted("a barrier of one", new CyclicBarrier(1)::await);
        said.of("a barrier of two, 1 ms", () -> new CyclicBarrier(2).await(1, TimeUnit.MILLISECONDS));
        Phaser phaser = new Phaser(1);
        said.line("arrive", phaser.arrive());
        said.interrupted("a phase passed", () -> phaser.awaitAdvanceInterruptibly(0));
        said.interrupted("a phase passed, uninterruptibly", () -> phaser.awaitAdvance(0));
        said.of("deregister", phaser::arriveAndDeregister);
        said.line("terminated", phaser.isTerminated());
        Exchanger<String> exchanger = new Exchanger<>();
        said.interrupted("exchange", () -> exchanger.exchange("a"));
        said.of("exchange, 1 ms", () -> exchanger.exchange("a", 1, TimeUnit.MILLISECONDS));
        return said.toString();
    }

    /** Queues, with an interrupt pending. */
    public static String queues() {
        Said said = new Said();
        var linked = new LinkedBlockingQueue<>(List.of(1));
        said.interrupted("linked: take", linked::take);
        said.interrupted("linked: poll(1 s)", () -> linked.poll(1, TimeUnit.SECONDS));
        said.interrupted("linked: put", () -> {
            linked.put(2);
            return "put";
        });
        var array = new ArrayBlockingQueue<Integer>(1);
        said.interrupted("array: put", () -> {
            array.put(1);
            return "put";
        });
        said.interrupted("array: offer(1 s)", () -> array.offer(1, 1, TimeUnit.SECONDS));
        said.interrupted("deque: take", new LinkedBlockingDeque<>(List.of(1))::take);
        var priority = new PriorityBlockingQueue<>(List.of(1));
        said.interrupted("priority: take", priority::take);
        said.interrupted("priority: poll(1 s)", () -> priority.poll(1, TimeUnit.SECONDS));
        var transfer = new LinkedTransferQueue<>(List.of(1));
        said.interrupted("transfer: take", transfer::take);
        said.interrupted("transfer: poll(1 ms)", () -> transfer.poll(1, TimeUnit.MILLISECONDS));
        var synchronous = new SynchronousQueue<Integer>();
        said.interrupted("synchronous: poll(1 ms)", () -> synchronous.poll(1, TimeUnit.MILLISECONDS));
        said.interrupted("synchronous: offer(1 ms)", () -> synchronous.offer(1, 1, TimeUnit.MILLISECONDS));
        return said.toString();
    }

    /** Futures and executors. */
    public static String futures() throws Exception {
        Said said = new Said();
        var done = CompletableFuture.completedFuture(1);
        var pending = new CompletableFuture<Integer>();
        said.interrupted("get, done", done::get);
        said.interrupted("get(1 s), done", () -> done.get(1, TimeUnit.SECONDS));
        said.interrupted("join, done", done::join);
        said.interrupted("get(1 ms), pending", () -> pending.get(1, TimeUnit.MILLISECONDS));
        said.of("get(0 ms), pending", () -> pending.get(0, TimeUnit.MILLISECONDS));
        var task = new FutureTask<>(() -> 2);
        said.interrupted("a task's get(1 ms), pending", () -> task.get(1, TimeUnit.MILLISECONDS));
        task.run();
        said.interrupted("a task's get, done", task::get);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        said.of("submit", () -> executor.submit(() -> 3).get());
        Callable<Integer> unfinished = () -> { // A quick one may be done before the interrupt is looked at, or not.
            Thread.sleep(3_600_000);
            return 1;
        };
        said.interrupted("invokeAll", () -> executor.invokeAll(List.of(unfinished)).size());
        said.interrupted("invokeAny", () -> executor.invokeAny(List.of(unfinished)));
        executor.shutdown();
        said.of("awaitTermination", () -> executor.awaitTermination(1, TimeUnit.SECONDS));
        said.interrupted("awaitTermination, terminated", () -> executor.awaitTermination(1, TimeUnit.SECONDS));
        said.of("execute, terminated", () -> {
            executor.execute(() -> {});
            return "taken";
        });

        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1);
        AtomicInteger runs = new AtomicInteger();
        var repeated = scheduler.scheduleAtFixedRate(
                () -> {
                    if (runs.incrementAndGet() == 3) {
                        throw new IllegalStateException("the third");
                    }
                },
                1,
                1,
                TimeUnit.MILLISECONDS);
        said.of("a repeated task that throws", repeated::get);
        said.line("its runs", runs);
        var late = scheduler.schedule(() -> 1, 1, TimeUnit.HOURS);
        scheduler.shutdown();
        said.line("a later task, shut down", late.isCancelled());
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        said.line("the same, told to drop it", late.isCancelled());
        said.of("awaitTermination", () -> scheduler.awaitTermination(1, TimeUnit.SECONDS));
        return said.toString();
    }

    /** Threads that haven't started, or have ended. */
    public static String threads() throws InterruptedException {
        Said said = new Said();
        Thread fresh = new Thread(() -> {}, "fresh");
        Thread ended = ended();
        said.interrupted("join, not started", () -> {
            fresh.join();
            return "joined";
        });
        said.of("join(a duration), not started", () -> fresh.join(Duration.ofMillis(1)));
        said.interrupted("join, ended", () -> {
            ended.join();
            return "joined";
        });
        said.of("join(-1)", () -> {
            ended.join(-1);
            return "joined";
        });
        said.of("join(a duration), ended", () -> ended.join(Duration.ofMillis(1)));
        said.of("start, ended", () -> {
            ended.start();
            return "started";
        });
        said.of("interrupt, ended", () -> {
            ended.interrupt();
            return ended.isInterrupted();
        });
        said.line("ended", ended.getState() + " " + ended.isAlive() + " " + ended.getThreadGroup());
        said.line("its stack", ended.getStackTrace().length);
        said.of("priority 11", () -> {
            fresh.setPriority(11);
            return "set";
        });
        said.of("no name", () -> {
            fresh.setName(null);
            return "set";
        });
        said.of("interrupt, not started", () -> {
            fresh.interrupt();
            return fresh.isInterrupted();
        });

        Thread sleeps = new Thread(() -> {
            try {
                Thread.sleep(100_000);
            } catch (InterruptedException e) {
                // Told to end.
            }
        });
        sleeps.start();
        said.of("setDaemon, started", () -> {
            sleeps.setDaemon(true);
            return "set";
        });
        said.line("a daemon", sleeps.isDaemon());
        sleeps.interrupt();
        sleeps.join();
        said.of("setDaemon, ended", () -> {
            sleeps.setDaemon(true);
            return sleeps.isDaemon();
        });

        Thread virtual = Thread.ofVirtual().unstarted(() -> {});
        said.line("virtual", virtual.isDaemon() + " " + virtual.getPriority() + " " + virtual.getThreadGroup().getName());
        said.of("virtual: setDaemon(false)", () -> {
            virtual.setDaemon(false);
            return "set";
        });
        said.of("virtual: setDaemon(true)", () -> {
            virtual.setDaemon(true);
            return "set";
        });
        said.line("virtual, not started", virtual.toString().replaceAll("#\\d+", "#n"));
        Thread named = Thread.ofVirtual().name("named").start(() -> {
            String me = Thread.currentThread().toString();
            said.line("virtual, running", me.replaceAll("#\\d+", "#n").replaceAll("@.*", ""));
        });
        named.join();
        said.line("virtual, ended", named.toString().replaceAll("#\\d+", "#n"));
        said.of("virtual: started twice", () -> {
            named.start();
            return "started";
        });
        return said.toString();
    }

    /** Threads that wait for a monitor, or on it. */
    public static String monitors() throws InterruptedException {
        Said said = new Said();
        Object monitor = new Object();
        synchronized (monitor) {
            synchronized (monitor) {
                monitor.wait(1);
                said.line("held, after a nested wait", Thread.holdsLock(monitor));
            }
            said.line("held, after the inner block", Thread.holdsLock(monitor));
        }
        said.of("a block that throws", () -> {
            synchronized (monitor) {
                throw new IllegalStateException("inside");
            }
        });
        said.line("held then", Thread.holdsLock(monitor));

        Thread waits = new Thread(() -> {
            synchronized (monitor) {
                try {
                    monitor.wait();
                    said.line("woken, interrupted", Thread.interrupted());
                } catch (InterruptedException e) {
                    said.line("thrown out of a wait, held", Thread.holdsLock(monitor));
                }
            }
        });
        waits.start();
        until(waits, Thread.State.WAITING);
        synchronized (monitor) {
            monitor.notify();
            until(waits, Thread.State.BLOCKED);
            waits.interrupt(); // Too late: it was notified.
            said.line("notified", waits.getState());
        }
        waits.join();

        Thread enters = new Thread(() -> {
            synchronized (monitor) {
                said.line("entered, interrupted", Thread.currentThread().isInterrupted());
            }
        });
        synchronized (monitor) {
            enters.start();
            until(enters, Thread.State.BLOCKED);
            enters.interrupt();
            said.line("interrupted at a monitor", enters.getState());
        }
        enters.join();
        return said.toString();
    }

    /** Parked threads. */
    public static String parks() throws InterruptedException {
        Said said = new Said();
        LockSupport.unpark(Thread.currentThread());
        LockSupport.unpark(Thread.currentThread());
        LockSupport.park(); // The permit.
        LockSupport.parkNanos(0);
        LockSupport.parkNanos(-1);
        LockSupport.parkUntil(0);
        LockSupport.unpark(null);
        LockSupport.unpark(ended());
        long from = System.nanoTime();
        LockSupport.parkNanos(20_000_000);
        said.line("one permit for two unparks", System.nanoTime() - from >= 15_000_000);
        said.interrupted("park", () -> {
            LockSupport.park();
            return "returned";
        });
        Thread parks = new Thread(() -> LockSupport.park("a reason"));
        parks.start();
        until(parks, Thread.State.WAITING);
        said.line("its blocker", LockSupport.getBlocker(parks));
        LockSupport.unpark(parks);
        parks.join();
        said.line("its blocker, ended", LockSupport.getBlocker(parks));
        Thread times = new Thread(() -> LockSupport.parkNanos("a time", 100_000_000_000L));
        times.start();
        until(times, Thread.State.TIMED_WAITING);
        said.line("the blocker of one that waits for a time", LockSupport.getBlocker(times));
        times.interrupt();
        times.join();
        return said.toString();
    }

    /** What takes a thread's exception. */
    public static String handlers() throws InterruptedException {
        Said said = new Said();
        Thread own = new Thread(
                () -> {
                    throw new IllegalStateException("one");
                },
                "own");
        own.setUncaughtExceptionHandler((t, e) ->
                said.line("its own", t.getName() + " " + e.getMessage() + " " + t.isAlive() + " " + t.getState()));
        own.start();
        own.join();
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> said.line("the default", t.getName() + " " + e.getMessage()));
        try {
            Thread none = new Thread(
                    () -> {
                        throw new Error("two");
                    },
                    "none");
            none.start();
            none.join();
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before);
        }
        Timer timer = new Timer(true);
        timer.cancel();
        said.of("a cancelled timer", () -> {
            timer.schedule(
                    new TimerTask() {
                        @Override
                        public void run() {}
                    },
                    1);
            return "scheduled";
        });
        return said.toString();
    }
}
