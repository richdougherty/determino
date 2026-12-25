package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimerTask;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Exchanger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Phaser;
import java.util.concurrent.RecursiveTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Programs with nothing wrong in them, that wait in the ways programs do: asleep, awake, with a time limit, for a pool, for a daemon.
 * Each has one outcome, and a search must find that one and tell of no other: no end that isn't there, nobody stuck.
 */
class OrdinaryProgramsTest {
    private static final int RUNS = 25;

    private static final Map<String, Program> PROGRAMS = new TreeMap<>();
    private static final Map<String, String> RIGHT = new TreeMap<>();

    private static void has(String name, Program program, String right) {
        PROGRAMS.put(name, program);
        RIGHT.put(name, right);
    }

    static {
        has("a scheduled task", OrdinaryProgramsTest::scheduled, "7");
        has("a task at a fixed rate", OrdinaryProgramsTest::atAFixedRate, "true");
        has("a timer", OrdinaryProgramsTest::timer, "ok");
        has("tryLock until it is free", OrdinaryProgramsTest::tryLockInALoop, "ok");
        has("compareAndSet until it is so", OrdinaryProgramsTest::compareAndSetInALoop, "2");
        has("poll with a time limit in a loop", OrdinaryProgramsTest::pollWithALimit, "3");
        has("poll in a loop", OrdinaryProgramsTest::pollInALoop, "3");
        has("a future asked in a loop", OrdinaryProgramsTest::isDoneInALoop, "5");
        has("sleeping in a loop", OrdinaryProgramsTest::sleepInALoop, "ok");
        has("join with a time limit in a loop", OrdinaryProgramsTest::joinWithALimit, "ok");
        has("wait with a time limit in a loop", OrdinaryProgramsTest::waitWithALimit, "ok");
        has("a future that times out", OrdinaryProgramsTest::orTimeout, "TimeoutException");
        has("a daemon that spins", OrdinaryProgramsTest::daemonSpins, "ok");
        has("a daemon that takes", OrdinaryProgramsTest::daemonTakes, "ok");
        has("spinning up to a deadline", OrdinaryProgramsTest::spinsUpToADeadline, "true");
        has("spinning until interrupted", OrdinaryProgramsTest::spinsUntilInterrupted, "ok");
        has("two that spin for each other", OrdinaryProgramsTest::spinningBarrier, "2");
        has("a parallel stream", OrdinaryProgramsTest::parallelStream, "190");
        has("fork and join", OrdinaryProgramsTest::forkAndJoin, "3");
        has("a phaser", OrdinaryProgramsTest::phaser, "1");
        has("spinning for a while, by a count of its own", OrdinaryProgramsTest::spinsAWhile, "true");
        has("spinning for a while, by a shared count", OrdinaryProgramsTest::spinsByASharedCount, "true");
        has("a file read byte by byte", OrdinaryProgramsTest::readsAFile, "true");
        has("a connection read byte by byte", OrdinaryProgramsTest::readsAConnection, "true");
        has("waiting for a file to be filled", OrdinaryProgramsTest::looksIntoAFile, "ok");
        has("a lock tried for an hour", OrdinaryProgramsTest::lockTriedForAnHour, "true");
        has("a future waited for up to an hour", OrdinaryProgramsTest::futureWithinAnHour, "7");
        has("an exchanger", OrdinaryProgramsTest::exchanger, "ab");
    }

    @TestFactory
    Stream<DynamicTest> onlyTheRightOutcome() {
        return Stream.of(Platform.sequential(), Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)).flatMap(on -> PROGRAMS.entrySet().stream()
                .map(p -> DynamicTest.dynamicTest(p.getKey() + ", " + on, () -> {
                    Search s = Determino.on(on).search(p.getValue(), RUNS);
                    assertEquals(Set.of(RIGHT.get(p.getKey())), s.outcomes(), s.toString());
                })));
    }

    static String twoShareADateFormat() throws InterruptedException {
        SimpleDateFormat shared = new SimpleDateFormat("yyyy-MM-dd");
        String[] said = new String[2];
        Thread ann = new Thread(() -> said[0] = shared.format(new Date(0)), "Ann"), bob = new Thread(() -> said[1] = shared.format(new Date(86_400_000L * 400)), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return said[0] + " " + said[1];
    }

    /** The class everybody knows is not for two threads. Making one took more bytecodes than a run was allowed, so every run was cut. */
    @Test
    void aDateFormatIsNotForTwo() {
        Search s = Determino.search(OrdinaryProgramsTest::twoShareADateFormat, 40);
        assertEquals(Set.of(), s.outcomes(Ending.CUT), s.toString());
        assertTrue(s.outcomes().stream().anyMatch(o -> !o.equals("1970-01-01 1971-02-05")), s.toString());
    }

    /** German is not among the locales with a shorter way, and takes twice the bytecodes. */
    @Test
    void aDateInGerman() {
        assertEquals("Do. 1970-01-01", Determino.on(Platform.sequential()).run(() -> new SimpleDateFormat("EEE yyyy-MM-dd", Locale.GERMANY).format(new Date(0))).outcome());
    }

    static volatile boolean go;

    static void nap(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static Thread started(Runnable r) {
        Thread t = new Thread(r, "other");
        t.start();
        return t;
    }

    /** Another thread that sleeps so long, and then sets the flag. */
    static Thread goAfter(long millis) {
        go = false;
        return started(() -> {
            nap(millis);
            go = true;
        });
    }

    static int scheduled() throws Exception {
        ScheduledExecutorService s = Executors.newScheduledThreadPool(1);
        try {
            return s.schedule(() -> 7, 5, TimeUnit.MILLISECONDS).get();
        } finally {
            s.shutdown();
        }
    }

    static boolean atAFixedRate() throws Exception {
        ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch three = new CountDownLatch(3);
        s.scheduleAtFixedRate(three::countDown, 1, 1, TimeUnit.MILLISECONDS);
        three.await();
        s.shutdownNow();
        return s.awaitTermination(1, TimeUnit.SECONDS);
    }

    static String timer() throws Exception {
        CountDownLatch rang = new CountDownLatch(1);
        new java.util.Timer(true).schedule(new TimerTask() {
            @Override
            public void run() {
                rang.countDown();
            }
        }, 5);
        rang.await();
        return "ok";
    }

    static String tryLockInALoop() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        Thread t = started(() -> {
            while (!lock.tryLock()) {}
            lock.unlock();
        });
        nap(5);
        lock.unlock();
        t.join();
        return "ok";
    }

    static int compareAndSetInALoop() throws Exception {
        AtomicInteger a = new AtomicInteger(1);
        Thread t = started(() -> {
            nap(3);
            a.set(0);
        });
        while (!a.compareAndSet(0, 2)) {
            Thread.onSpinWait();
        }
        t.join();
        return a.get();
    }

    static int pollWithALimit() throws Exception {
        LinkedBlockingQueue<Integer> q = new LinkedBlockingQueue<>();
        Thread t = started(() -> {
            nap(5);
            q.add(3);
        });
        Integer x;
        do {
            x = q.poll(1, TimeUnit.MILLISECONDS);
        } while (x == null);
        t.join();
        return x;
    }

    static int pollInALoop() throws Exception {
        ConcurrentLinkedQueue<Integer> q = new ConcurrentLinkedQueue<>();
        Thread t = started(() -> {
            nap(5);
            q.add(3);
        });
        Integer x;
        while ((x = q.poll()) == null) {
            Thread.yield();
        }
        t.join();
        return x;
    }

    static int isDoneInALoop() throws Exception {
        CompletableFuture<Integer> f = CompletableFuture.supplyAsync(() -> {
            nap(2);
            return 5;
        });
        while (!f.isDone()) {}
        return f.get();
    }

    static String sleepInALoop() throws Exception {
        Thread t = goAfter(20);
        while (!go) {
            Thread.sleep(1);
        }
        t.join();
        return "ok";
    }

    static String joinWithALimit() throws Exception {
        Thread t = started(() -> nap(5));
        while (t.isAlive()) {
            t.join(1);
        }
        return "ok";
    }

    static String waitWithALimit() throws Exception {
        Object lock = new Object();
        Thread t = goAfter(5);
        synchronized (lock) {
            while (!go) {
                lock.wait(1);
            }
        }
        t.join();
        return "ok";
    }

    static String orTimeout() {
        try {
            return "came: " + new CompletableFuture<Integer>().orTimeout(5, TimeUnit.MILLISECONDS).join();
        } catch (CompletionException e) {
            return e.getCause().getClass().getSimpleName();
        }
    }

    static String daemonSpins() {
        go = false;
        Thread d = new Thread(() -> {
            while (true) {
                if (go) {
                    Thread.onSpinWait();
                } else {
                    Thread.yield();
                }
            }
        }, "daemon");
        d.setDaemon(true);
        d.start();
        go = true;
        return "ok";
    }

    static String daemonTakes() throws Exception {
        ArrayBlockingQueue<Integer> q = new ArrayBlockingQueue<>(1);
        Thread d = new Thread(() -> {
            try {
                while (true) {
                    q.take();
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }, "daemon");
        d.setDaemon(true);
        d.start();
        q.put(1);
        q.put(2);
        return "ok";
    }

    static boolean spinsUpToADeadline() throws Exception {
        Thread t = goAfter(1);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (!go && System.nanoTime() < end) {
            Thread.onSpinWait();
        }
        boolean came = go;
        t.join();
        return came;
    }

    static String spinsUntilInterrupted() throws Exception {
        Thread t = started(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                Thread.onSpinWait();
            }
        });
        nap(3);
        t.interrupt();
        t.join();
        return "ok";
    }

    static int spinningBarrier() throws Exception {
        AtomicInteger here = new AtomicInteger();
        Runnable r = () -> {
            here.incrementAndGet();
            while (here.get() < 2) {}
        };
        Thread a = started(r), b = started(r);
        a.join();
        b.join();
        return here.get();
    }

    static int parallelStream() {
        return IntStream.range(0, 20).parallel().sum();
    }

    static final class Fib extends RecursiveTask<Integer> {
        private final int n;

        Fib(int n) {
            this.n = n;
        }

        @Override
        protected Integer compute() {
            if (n < 2) {
                return n;
            }
            Fib one = new Fib(n - 1);
            one.fork();
            return new Fib(n - 2).compute() + one.join();
        }
    }

    static int forkAndJoin() {
        return new ForkJoinPool(2).invoke(new Fib(4));
    }

    static int phaser() throws Exception {
        Phaser p = new Phaser(2);
        Thread t = started(p::arriveAndAwaitAdvance);
        p.arriveAndAwaitAdvance();
        t.join();
        return p.getPhase();
    }

    static volatile boolean done;

    /** The thread that spins is not waiting for the one with the time limit: no hour passes meanwhile. */
    static boolean spinsAWhile() throws Exception {
        done = false;
        Thread t = started(() -> {
            for (int i = 0; i < 30 && !go; i++) {
                Thread.onSpinWait();
            }
            done = true;
        });
        t.join(TimeUnit.HOURS.toMillis(1));
        return done;
    }

    static boolean spinsByASharedCount() throws Exception {
        done = false;
        AtomicInteger count = new AtomicInteger();
        Thread t = started(() -> {
            while (count.incrementAndGet() < 30) {
                Thread.onSpinWait();
            }
            done = true;
        });
        t.join(TimeUnit.HOURS.toMillis(1));
        return done && count.get() == 30;
    }

    /** A pool's thread on its way out spins for a lock, some times, and was taken for one that waits awake: "3 false". On AArch64 a pool's runs are too long to end in so few. */
    @Test
    void aPoolGivenAnHourToEnd() {
        assertEquals(Set.of("3 true"), Determino.search(OrdinaryProgramsTest::poolGivenAnHour, 300).outcomes());
    }

    static String poolGivenAnHour() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Integer> a = pool.submit(() -> 1), b = pool.submit(() -> 2);
        int sum = a.get() + b.get();
        pool.shutdown();
        return sum + " " + pool.awaitTermination(1, TimeUnit.HOURS);
    }

    static boolean readsAFile() throws Exception {
        done = false;
        try (FileOutputStream out = new FileOutputStream("bytes")) {
            out.write(new byte[30]);
        }
        Thread t = started(() -> {
            try (FileInputStream in = new FileInputStream("bytes")) {
                while (in.read() != -1) {
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            done = true;
        });
        t.join(TimeUnit.HOURS.toMillis(1));
        return done;
    }

    static boolean readsAConnection() throws Exception {
        done = false;
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket to = new Socket(server.getInetAddress(), server.getLocalPort()); Socket from = server.accept()) {
            to.getOutputStream().write(new byte[30]);
            to.shutdownOutput();
            Thread t = started(() -> {
                try {
                    while (from.getInputStream().read() != -1) {
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                done = true;
            });
            t.join(TimeUnit.HOURS.toMillis(1));
            return done;
        }
    }

    /** It reads the file again and again, and does wait for the one that sleeps. */
    static String looksIntoAFile() throws Exception {
        try (FileOutputStream out = new FileOutputStream("word")) {
            out.write('-');
        }
        Thread t = started(() -> {
            nap(20);
            try (FileOutputStream out = new FileOutputStream("word")) {
                out.write('+');
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        int read;
        do {
            try (FileInputStream in = new FileInputStream("word")) {
                read = in.read();
            }
        } while (read != '+');
        t.join();
        return "ok";
    }

    static boolean lockTriedForAnHour() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        Thread t = started(() -> {
            lock.lock();
            lock.unlock();
        });
        boolean had = lock.tryLock(1, TimeUnit.HOURS);
        if (had) {
            lock.unlock();
        }
        t.join();
        return had;
    }

    static int futureWithinAnHour() throws Exception {
        return CompletableFuture.supplyAsync(() -> 7).get(1, TimeUnit.HOURS);
    }

    static String exchanger() throws Exception {
        Exchanger<String> x = new Exchanger<>();
        String[] got = new String[1];
        Thread t = started(() -> {
            try {
                got[0] = x.exchange("a");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        String mine = x.exchange("b");
        t.join();
        return mine + got[0];
    }
}
