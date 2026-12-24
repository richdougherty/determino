package examples.threads;

import java.net.ServerSocket;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Threads that a test leaves behind when it returns. */
public final class LeftWaiting {
    private LeftWaiting() {}

    private static final ExecutorService SHARED = Executors.newFixedThreadPool(2);

    public static String pool() throws Exception {
        return Executors.newFixedThreadPool(2).submit(() -> "x").get();
    }

    public static String shared() throws Exception {
        return SHARED.submit(() -> "x").get();
    }

    public static String scheduled() throws Exception {
        return Executors.newScheduledThreadPool(1).schedule(() -> "x", 1, TimeUnit.SECONDS).get();
    }

    public static String forkJoin() throws Exception {
        return new ForkJoinPool(2).submit((Callable<String>) () -> "x").get();
    }

    public static String timer() throws Exception {
        CountDownLatch ran = new CountDownLatch(1);
        new Timer().schedule(
                new TimerTask() {
                    @Override
                    public void run() {
                        ran.countDown();
                    }
                },
                10);
        ran.await();
        return "x";
    }

    public static String server() throws Exception {
        ServerSocket server = new ServerSocket(8080);
        new Thread(() -> {
                    try {
                        server.accept();
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                })
                .start();
        return "x";
    }

    /** Its housekeeping goes on every second, and is never cancelled. */
    public static String periodic() {
        Executors.newScheduledThreadPool(1).scheduleAtFixedRate(() -> {}, 1, 1, TimeUnit.SECONDS);
        return "x";
    }

    /** Logging has a shutdown hook. */
    public static String logged() throws Exception {
        Logger.getLogger("left").log(Level.FINE, "not shown");
        return pool();
    }

    public static String systemLogged() throws Exception {
        System.getLogger("left").log(System.Logger.Level.DEBUG, "not shown");
        return pool();
    }

    public static String loggedPeriodic() {
        Logger.getLogger("left").log(Level.FINE, "not shown");
        return periodic();
    }

    public static String hook() throws Exception {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook")));
        return pool();
    }

    /** The hook runs once the thread that has work to do has done it. */
    public static String hookAfterWork() throws Exception {
        hook();
        new Thread(() -> {
                    try {
                        Thread.sleep(1_000);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    System.out.println("worked");
                })
                .start();
        return "x";
    }

    public static String hookStarved() throws Exception {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook")));
        return starved();
    }

    /** The test itself is stuck. */
    public static String hookAndMainStuck() throws Exception {
        hook();
        new CountDownLatch(1).await();
        return "x";
    }

    /** The hook waits for the pool's worker, which has nothing to do and never ends. */
    public static String hookStuck() throws Exception {
        Thread[] worker = new Thread[1];
        ExecutorService one = Executors.newSingleThreadExecutor(r -> worker[0] = new Thread(r));
        one.submit(() -> "x").get();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                worker[0].join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }));
        return "x";
    }

    /** A task that comes a little after the test has returned, and fails it. */
    public static String late() {
        Executors.newScheduledThreadPool(1).schedule(() -> System.exit(3), 5, TimeUnit.SECONDS);
        return "x";
    }

    public static void main(String[] args) throws Exception {
        pool();
    }

    /** A task that waits for one which nobody runs: the pool's one worker is busy. */
    public static String starved() {
        ExecutorService one = Executors.newSingleThreadExecutor();
        one.submit(() -> one.submit(() -> "x").get());
        return "x";
    }

    /** Two threads that wait for each other's lock, and an idle worker. */
    public static String locked() throws Exception {
        pool();
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        CountDownLatch both = new CountDownLatch(2);
        both(a, b, both);
        both(b, a, both);
        return "x";
    }

    /** Two classes whose initialisers use each other, each in a thread of its own. */
    public static String initialising() throws Exception {
        new Thread(() -> Left.touch()).start();
        new Thread(() -> Right.touch()).start();
        return "x";
    }

    private static final CountDownLatch INSIDE = new CountDownLatch(2);

    private static int meet(java.util.function.IntSupplier other) {
        INSIDE.countDown();
        try {
            INSIDE.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return other.getAsInt();
    }

    private static final class Left {
        static final int VALUE = meet(() -> Right.VALUE);

        static void touch() {}
    }

    private static final class Right {
        static final int VALUE = meet(() -> Left.VALUE);

        static void touch() {}
    }

    /** One has the monitor that the other wants, and waits for the other to end. */
    public static String joinsUnderALock() throws Exception {
        Object lock = new Object();
        CountDownLatch has = new CountDownLatch(1);
        Thread wants = new Thread(() -> {
            try {
                has.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            synchronized (lock) {
                has.countDown();
            }
        });
        new Thread(() -> {
                    synchronized (lock) {
                        has.countDown();
                        try {
                            wants.join();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                })
                .start();
        wants.start();
        return "x";
    }

    private static void start(Callable<?> c) {
        started(c);
    }

    private static Thread started(Callable<?> c) {
        Thread t = new Thread(() -> {
            try {
                c.call();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        t.start();
        return t;
    }

    /** A thread of the test's own, which waits for something to do. */
    public static String taker() {
        java.util.concurrent.BlockingQueue<String> queue = new java.util.concurrent.LinkedBlockingQueue<>();
        start(queue::take);
        return "x";
    }

    public static String latch() {
        CountDownLatch never = new CountDownLatch(1);
        start(() -> {
            never.await();
            return null;
        });
        return "x";
    }

    public static String waiter() {
        Object o = new Object();
        start(() -> {
            synchronized (o) {
                o.wait();
            }
            return null;
        });
        return "x";
    }

    /** It looks for something to do every second. */
    public static String poller() {
        start(() -> {
            while (true) {
                Thread.sleep(1_000);
            }
        });
        return "x";
    }

    /** One waits for a lock that the other never gives back, as it waits for something else. */
    public static String wantsALockForGood() {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch never = new CountDownLatch(1);
        for (int i = 0; i < 2; i++) {
            start(() -> {
                lock.lock();
                never.await();
                return null;
            });
        }
        return "x";
    }

    /** Each waits for the other's latch, and the test may wait for them. */
    public static String crossedLatches(boolean joins) throws Exception {
        CountDownLatch a = new CountDownLatch(1);
        CountDownLatch b = new CountDownLatch(1);
        Thread first = started(() -> {
            a.await();
            b.countDown();
            return null;
        });
        Thread second = started(() -> {
            b.await();
            a.countDown();
            return null;
        });
        if (joins) {
            first.join();
            second.join();
        }
        return "x";
    }

    /** Two readers who each want to write as well, and the test may wait for them. */
    public static String crossedReaders(boolean joins) throws Exception {
        java.util.concurrent.locks.ReentrantReadWriteLock lock = new java.util.concurrent.locks.ReentrantReadWriteLock();
        CountDownLatch both = new CountDownLatch(2);
        Callable<?> upgrades = () -> {
            lock.readLock().lock();
            both.countDown();
            both.await();
            lock.writeLock().lock();
            return null;
        };
        Thread first = started(upgrades);
        Thread second = started(upgrades);
        if (joins) {
            first.join();
            second.join();
        }
        return "x";
    }

    /** The test waits for a thread that waits for nothing it will get. */
    public static String mainJoins() throws Exception {
        Thread t = new Thread(() -> {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        t.start();
        t.join();
        return "x";
    }

    private static void both(ReentrantLock first, ReentrantLock then, CountDownLatch both) {
        new Thread(() -> {
                    first.lock();
                    both.countDown();
                    try {
                        both.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    then.lock();
                })
                .start();
    }
}
