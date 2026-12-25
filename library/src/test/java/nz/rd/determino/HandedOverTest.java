package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimerTask;
import java.util.TreeMap;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.StampedLock;
import java.util.stream.Stream;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A plain field handed from one thread to another in the ways that Java and the JDK promise are in order. None may be named as shared
 * without an order ({@link Search#unordered}), and on a processor too only the new value may be seen.
 */
class HandedOverTest {
    static class Box {
        int value;

        Box(int value) {
            this.value = value;
        }
    }

    interface Work {
        void run() throws Exception;
    }

    static Thread go(Work work) {
        Thread t = new Thread(() -> {
            try {
                work.run();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        t.start();
        return t;
    }

    static int through(BlockingQueue<Box> queue) throws InterruptedException {
        go(() -> {
            Box b = new Box(0);
            b.value = 1;
            queue.put(b);
        });
        return queue.take().value;
    }

    /** Asks again and again until it is there. */
    static int polled(Callable<Box> there) throws Exception {
        Box b;
        while ((b = there.call()) == null) {
            Thread.yield();
        }
        return b.value;
    }

    static volatile boolean set;

    static class Sum extends RecursiveTask<Box> {
        int n;

        Sum(int n) {
            this.n = n;
        }

        @Override
        protected Box compute() {
            if (n < 2) {
                return new Box(n);
            }
            Sum one = new Sum(n - 1);
            one.fork();
            Box b = new Sum(n - 2).compute();
            b.value += one.join().value;
            return b;
        }
    }

    static final Map<String, Program> WAYS = new TreeMap<>();

    private static void way(String name, Program program) {
        WAYS.put(name, program);
    }

    // Each gives 1.
    static {
        way("Thread.isAlive", () -> {
            Box b = new Box(0);
            Thread t = go(() -> b.value = 1);
            while (t.isAlive()) {
                Thread.yield();
            }
            return b.value;
        });
        way("Thread.getState", () -> {
            Box b = new Box(0);
            Thread t = go(() -> b.value = 1);
            while (t.getState() != Thread.State.TERMINATED) {
                Thread.yield();
            }
            return b.value;
        });
        way("Thread.join(Duration)", () -> {
            Box b = new Box(0);
            Thread t = go(() -> b.value = 1);
            while (!t.join(Duration.ofMillis(1))) {
            }
            return b.value;
        });
        way("join by way of a third", () -> {
            Box b = new Box(0);
            Thread t = go(() -> b.value = 1);
            go(t::join).join();
            return b.value;
        });
        way("Thread.interrupt", () -> {
            Box b = new Box(0);
            int[] got = new int[1];
            Thread t = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    Thread.onSpinWait();
                }
                got[0] = b.value;
            });
            t.start();
            b.value = 1;
            t.interrupt();
            t.join();
            return got[0];
        });
        way("an interrupted sleep", () -> {
            Box b = new Box(0);
            int[] got = new int[1];
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(100_000);
                } catch (InterruptedException e) {
                    got[0] = b.value;
                }
            });
            t.start();
            b.value = 1;
            t.interrupt();
            t.join();
            return got[0];
        });
        way("notify", () -> {
            Box b = new Box(0);
            go(() -> {
                synchronized (b) {
                    b.value = 1;
                    b.notify();
                }
            });
            synchronized (b) {
                while (b.value == 0) {
                    b.wait();
                }
                return b.value;
            }
        });
        way("Condition", () -> {
            ReentrantLock lock = new ReentrantLock();
            var set = lock.newCondition();
            Box b = new Box(0);
            go(() -> {
                lock.lock();
                b.value = 1;
                set.signal();
                lock.unlock();
            });
            lock.lock();
            while (b.value == 0) {
                set.await();
            }
            int got = b.value;
            lock.unlock();
            return got;
        });
        way("unpark", () -> {
            set = false;
            Box b = new Box(0);
            Thread main = Thread.currentThread();
            go(() -> {
                b.value = 1;
                set = true;
                LockSupport.unpark(main);
            });
            while (!set) {
                LockSupport.park();
            }
            return b.value;
        });
        way("StampedLock", () -> {
            StampedLock lock = new StampedLock();
            Box b = new Box(0);
            Thread t = go(() -> {
                long s = lock.writeLock();
                b.value++;
                lock.unlockWrite(s);
            });
            long s = lock.readLock();
            int got = b.value;
            lock.unlockRead(s);
            t.join();
            return b.value;
        });
        way("an uncaught exception's handler", () -> {
            Box b = new Box(0);
            CountDownLatch told = new CountDownLatch(1);
            Box seen = new Box(0);
            Thread t = new Thread(() -> {
                b.value = 1;
                throw new IllegalStateException();
            });
            t.setUncaughtExceptionHandler((x, e) -> {
                seen.value = b.value;
                told.countDown();
            });
            t.start();
            told.await();
            return seen.value;
        });
        way("ArrayBlockingQueue", () -> {
            return through(new ArrayBlockingQueue<>(1));
        });
        way("LinkedBlockingQueue", () -> {
            return through(new LinkedBlockingQueue<>());
        });
        way("LinkedBlockingDeque", () -> {
            return through(new LinkedBlockingDeque<>());
        });
        way("LinkedTransferQueue", () -> {
            return through(new LinkedTransferQueue<>());
        });
        way("SynchronousQueue", () -> {
            return through(new SynchronousQueue<>());
        });
        way("SynchronousQueue, fair", () -> {
            return through(new SynchronousQueue<>(true));
        });
        way("ConcurrentLinkedQueue", () -> {
            var q = new ConcurrentLinkedQueue<Box>();
            go(() -> q.add(new Box(1)));
            return polled(q::poll);
        });
        way("ConcurrentLinkedDeque", () -> {
            var q = new ConcurrentLinkedDeque<Box>();
            go(() -> q.add(new Box(1)));
            return polled(q::poll);
        });
        way("ConcurrentHashMap", () -> {
            var m = new ConcurrentHashMap<String, Box>();
            go(() -> m.put("a", new Box(1)));
            return polled(() -> m.get("a"));
        });
        way("ConcurrentSkipListMap", () -> {
            var m = new ConcurrentSkipListMap<String, Box>();
            go(() -> m.put("a", new Box(1)));
            return polled(() -> m.get("a"));
        });
        way("CopyOnWriteArrayList", () -> {
            var l = new CopyOnWriteArrayList<Box>();
            go(() -> l.add(new Box(1)));
            return polled(() -> l.isEmpty() ? null : l.get(0));
        });
        way("AtomicReference", () -> {
            var a = new AtomicReference<Box>();
            go(() -> a.set(new Box(1)));
            return polled(a::get);
        });
        way("lazySet and getAcquire", () -> {
            var a = new AtomicReference<Box>();
            go(() -> a.lazySet(new Box(1)));
            return polled(a::getAcquire);
        });
        way("Exchanger", () -> {
            var x = new Exchanger<Box>();
            go(() -> x.exchange(new Box(2)));
            Thread t = go(() -> {
            });
            t.join();
            return x.exchange(new Box(1)).value - 1;
        });
        way("Phaser", () -> {
            Phaser p = new Phaser(2);
            Box b = new Box(0);
            go(() -> {
                b.value = 1;
                p.arrive();
            });
            p.arriveAndAwaitAdvance();
            return b.value;
        });
        way("CyclicBarrier", () -> {
            CyclicBarrier p = new CyclicBarrier(2);
            Box b = new Box(0);
            go(() -> {
                b.value = 1;
                p.await();
            });
            p.await();
            return b.value;
        });
        way("CountDownLatch", () -> {
            CountDownLatch p = new CountDownLatch(1);
            Box b = new Box(0);
            go(() -> {
                b.value = 1;
                p.countDown();
            });
            p.await();
            return b.value;
        });
        way("Semaphore", () -> {
            Semaphore p = new Semaphore(0);
            Box b = new Box(0);
            go(() -> {
                b.value = 1;
                p.release();
            });
            p.acquire();
            return b.value;
        });
        way("CompletableFuture", () -> {
            return CompletableFuture.supplyAsync(() -> new Box(0)).thenApplyAsync(b -> {
                b.value++;
                return b;
            }).get().value;
        });
        way("FutureTask", () -> {
            var f = new FutureTask<Box>(() -> new Box(1));
            go(f::run);
            return f.get().value;
        });
        way("a pool's Future", () -> {
            var e = Executors.newFixedThreadPool(2);
            Box b = new Box(-1);
            e.submit(() -> b.value++).get();
            e.submit(() -> b.value++).get();
            e.shutdown();
            return b.value;
        });
        way("awaitTermination", () -> {
            var e = Executors.newSingleThreadExecutor();
            Box b = new Box(-1);
            e.execute(() -> b.value++);
            e.execute(() -> b.value++);
            e.shutdown();
            e.awaitTermination(1, TimeUnit.DAYS);
            return b.value;
        });
        way("a scheduled task", () -> {
            var e = Executors.newScheduledThreadPool(1);
            Box b = new Box(0);
            e.schedule(() -> b.value++, 1, TimeUnit.MILLISECONDS).get();
            e.shutdown();
            return b.value;
        });
        way("Timer", () -> {
            var t = new java.util.Timer(true);
            Box b = new Box(0);
            CountDownLatch ran = new CountDownLatch(1);
            t.schedule(new TimerTask() {
                @Override public void run() {
                    b.value++;
                    ran.countDown();
                }
            }, 1);
            ran.await();
            return b.value;
        });
        way("fork and join", () -> {
            return new ForkJoinPool(2).invoke(new Sum(2)).value;
        });
        way("a parallel stream", () -> {
            return List.of(new Box(0), new Box(-1)).parallelStream().map(b -> {
                b.value++;
                return b;
            }).mapToInt(b -> b.value).sum();
        });
    }

    static Stream<String> ways() {
        return WAYS.keySet().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ways")
    void isInOrder(String way) {
        Program program = WAYS.get(way);
        Search turns = Determino.search(program, 100);
        assertEquals(Set.of(), turns.unordered(), way);
        assertEquals(Set.of("1"), turns.outcomes(), way);
        assertEquals(Set.of("1"), Determino.on(Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)).search(program, 100).outcomes(), way);
    }

    static String eachWritesAndReadsTheOthers() throws InterruptedException {
        AtomicInteger x = new AtomicInteger(), y = new AtomicInteger(), read = new AtomicInteger();
        Thread t = new Thread(() -> {
            x.setRelease(1);
            read.set(y.getAcquire());
        });
        t.start();
        y.setRelease(1);
        int other = x.getAcquire();
        t.join();
        return read.get() + " " + other;
    }

    /** A gap that is known, and told in the README: where threads take turns nothing warns of accesses weaker than volatile. */
    @Test
    void weakAccessesAreNotWarnedOf() {
        Search turns = Determino.search(HandedOverTest::eachWritesAndReadsTheOthers, 5_000);
        turns.assertAlways(o -> !o.equals("0 0"));
        assertEquals(Set.of("0 1", "1 0", "1 1"), turns.outcomes());
        assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"),
                Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2)).search(HandedOverTest::eachWritesAndReadsTheOthers, 5_000).outcomes());
    }
}
