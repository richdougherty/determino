package examples.threads;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.logging.Logger;
import java.util.stream.IntStream;

/**
 * What ordinary tests of concurrent code look like, all of them right: each returns "ok" on any schedule. Several leave a
 * pool or a timer running, several write a line to a log, and several do both.
 */
public final class OrdinaryShapes {
    private OrdinaryShapes() {}

    private static final Logger LOG = Logger.getLogger("shapes");
    private static volatile boolean flag;

    private static String ok(boolean right) {
        return right ? "ok" : "wrong";
    }

    private static TimerTask counting(CountDownLatch latch) {
        return new TimerTask() {
            @Override
            public void run() {
                latch.countDown();
            }
        };
    }

    public static String timerLeft() throws Exception {
        CountDownLatch ran = new CountDownLatch(1);
        new Timer().schedule(counting(ran), 10);
        ran.await();
        return "ok";
    }

    public static String periodicTimerLeftLogged() throws Exception {
        LOG.info("started");
        CountDownLatch ran = new CountDownLatch(3);
        new Timer("ticks").scheduleAtFixedRate(counting(ran), 1, 100);
        ran.await();
        return "ok";
    }

    public static String cachedPoolLeftLogged() throws Exception {
        LOG.warning("started");
        return Executors.newCachedThreadPool().submit(() -> "ok").get();
    }

    public static String forkJoinPoolLeftLogged() throws Exception {
        LOG.info("started");
        return new ForkJoinPool(2).submit(() -> "ok").get();
    }

    public static String commonPoolLogged() throws Exception {
        LOG.info("started");
        return CompletableFuture.supplyAsync(() -> {
                    LOG.info("inside");
                    return "ok";
                })
                .get();
    }

    public static String virtualThreadLogged() throws Exception {
        AtomicReference<String> result = new AtomicReference<>();
        Thread.startVirtualThread(() -> {
                    LOG.info("inside");
                    result.set("ok");
                })
                .join();
        return result.get();
    }

    public static String virtualThreadPerTask() throws Exception {
        try (ExecutorService e = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                int k = i;
                futures.add(e.submit(() -> {
                    Thread.sleep(k);
                    return k;
                }));
            }
            int sum = 0;
            for (Future<Integer> f : futures) {
                sum += f.get();
            }
            return ok(sum == 10);
        }
    }

    public static String consumerToldToStop() throws Exception {
        LinkedBlockingQueue<Integer> queue = new LinkedBlockingQueue<>();
        AtomicInteger sum = new AtomicInteger();
        Thread consumer = new Thread(() -> {
            try {
                for (int x = queue.take(); x >= 0; x = queue.take()) {
                    sum.addAndGet(x);
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        consumer.start();
        for (int i = 0; i < 5; i++) {
            queue.put(i);
        }
        queue.put(-1);
        consumer.join();
        return ok(sum.get() == 10);
    }

    public static String consumerInterrupted() throws Exception {
        ArrayBlockingQueue<Integer> queue = new ArrayBlockingQueue<>(1);
        AtomicInteger seen = new AtomicInteger();
        Thread consumer = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    queue.take();
                    seen.incrementAndGet();
                }
            } catch (InterruptedException e) {
                seen.addAndGet(100);
            }
        });
        consumer.start();
        queue.put(1);
        while (seen.get() < 1) {
            Thread.sleep(1);
        }
        consumer.interrupt();
        consumer.join();
        return ok(seen.get() == 101 || seen.get() == 1); // Interrupted in take, or just before it looked.
    }

    public static String daemonPollerLeft() throws Exception {
        AtomicInteger polls = new AtomicInteger();
        Thread poller = new Thread(() -> {
            while (true) {
                polls.incrementAndGet();
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        poller.setDaemon(true);
        poller.start();
        while (polls.get() < 3) {
            Thread.sleep(1);
        }
        return "ok";
    }

    public static String daemonPollerLeftLogged() throws Exception {
        LOG.info("started");
        return daemonPollerLeft();
    }

    public static String spinsOnAFlag() throws Exception {
        flag = false;
        Thread t = new Thread(() -> {
            while (!flag) {
                Thread.onSpinWait();
            }
        });
        t.start();
        flag = true;
        t.join();
        return "ok";
    }

    public static String yieldsOnAFlag() throws Exception {
        flag = false;
        Thread t = new Thread(() -> {
            while (!flag) {
                Thread.yield();
            }
        });
        t.start();
        Thread.sleep(3);
        flag = true;
        t.join();
        return "ok";
    }

    public static String awaitsTermination() throws Exception {
        AtomicInteger n = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        for (int i = 0; i < 6; i++) {
            pool.execute(n::incrementAndGet);
        }
        pool.shutdown();
        return ok(pool.awaitTermination(5, TimeUnit.SECONDS) && n.get() == 6);
    }

    public static String invokesAll() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            int sum = 0;
            for (Future<Integer> f : pool.invokeAll(List.<Callable<Integer>>of(() -> 1, () -> 2, () -> 3))) {
                sum += f.get();
            }
            return ok(sum == 6);
        } finally {
            pool.shutdownNow();
        }
    }

    public static String givesUpOnAFuture() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<Integer> slow = pool.submit(() -> {
            Thread.sleep(10_000);
            return 1;
        });
        try {
            slow.get(50, TimeUnit.MILLISECONDS);
            return "wrong";
        } catch (TimeoutException e) {
            slow.cancel(true);
            pool.shutdown();
            return ok(pool.awaitTermination(1, TimeUnit.SECONDS));
        }
    }

    public static String readWriteLock() throws Exception {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        Map<Integer, Integer> map = new HashMap<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            int k = i;
            Thread t = new Thread(() -> {
                lock.writeLock().lock();
                try {
                    map.merge(0, k, Integer::sum);
                } finally {
                    lock.writeLock().unlock();
                }
                lock.readLock().lock();
                try {
                    map.get(0);
                } finally {
                    lock.readLock().unlock();
                }
            });
            threads.add(t);
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return ok(map.get(0) == 6);
    }

    public static String condition() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        Condition changed = lock.newCondition();
        boolean[] ready = {false};
        new Thread(() -> {
                    lock.lock();
                    try {
                        ready[0] = true;
                        changed.signalAll();
                    } finally {
                        lock.unlock();
                    }
                })
                .start();
        lock.lock();
        try {
            while (!ready[0]) {
                changed.await();
            }
        } finally {
            lock.unlock();
        }
        return "ok";
    }

    public static String waitAndNotify() throws Exception {
        Object monitor = new Object();
        boolean[] ready = {false};
        new Thread(() -> {
                    synchronized (monitor) {
                        ready[0] = true;
                        monitor.notifyAll();
                    }
                })
                .start();
        synchronized (monitor) {
            while (!ready[0]) {
                monitor.wait(1_000);
            }
        }
        return "ok";
    }

    public static String barrier() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(3);
        AtomicInteger n = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        for (int i = 0; i < 3; i++) {
            pool.submit(() -> {
                barrier.await();
                return n.incrementAndGet();
            });
        }
        pool.shutdown();
        return ok(pool.awaitTermination(1, TimeUnit.MINUTES) && n.get() == 3);
    }

    public static String parallelStream() {
        return ok(IntStream.range(0, 1_000).parallel().sum() == 499_500);
    }

    public static String builderHandedOverByJoin() throws Exception {
        StringBuilder sb = new StringBuilder();
        Thread t = new Thread(() -> sb.append("ok"));
        t.start();
        t.join();
        return sb.toString();
    }

    public static String formatPerThread() throws Exception {
        ThreadLocal<SimpleDateFormat> format = ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM"));
        return formatted(() -> format.get().format(new Date(0)));
    }

    public static String formatUnderALock() throws Exception {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM");
        return formatted(() -> {
            synchronized (format) {
                return format.format(new Date(0));
            }
        });
    }

    private static String formatted(Callable<String> c) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<String> a = pool.submit(c);
        Future<String> b = pool.submit(c);
        String both = a.get() + " " + b.get();
        pool.shutdown();
        return ok(both.equals("1970-01 1970-01"));
    }

    public static String taskThrowsLogged() throws Exception {
        LOG.info("started");
        try {
            Executors.newFixedThreadPool(1)
                    .submit(() -> {
                        throw new IOException("meant");
                    })
                    .get();
            return "wrong";
        } catch (ExecutionException e) {
            return ok(e.getCause() instanceof IOException);
        }
    }

    public static String temporaryFile() throws Exception {
        Path file = Files.createTempFile("shapes", "txt");
        file.toFile().deleteOnExit();
        Files.writeString(file, "ok");
        return Files.readString(file);
    }

    public static String temporaryFileInAPoolLeft() throws Exception {
        Path file = Files.createTempFile("shapes", "txt");
        file.toFile().deleteOnExit();
        return Executors.newFixedThreadPool(1)
                .submit(() -> {
                    Files.writeString(file, "ok");
                    return Files.readString(file);
                })
                .get();
    }

    public static String serverThreadLeftLogged() throws Exception {
        LOG.info("started");
        ServerSocket server = new ServerSocket(0);
        new Thread(() -> {
                    try {
                        while (true) {
                            try (Socket s = server.accept()) {
                                s.getOutputStream().write("ok\n".getBytes(StandardCharsets.UTF_8));
                            }
                        }
                    } catch (IOException e) {
                        // Closed.
                    }
                })
                .start();
        try (Socket s = new Socket("localhost", server.getLocalPort())) {
            return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
        }
    }

    public static String scheduledPoolLeftLogged() throws Exception {
        LOG.info("started");
        ScheduledExecutorService pool = Executors.newSingleThreadScheduledExecutor();
        pool.scheduleWithFixedDelay(() -> {}, 1, 1, TimeUnit.HOURS);
        return pool.schedule(() -> "ok", 1, TimeUnit.SECONDS).get();
    }

    public static String futureCompletedByTimeoutLogged() throws Exception {
        LOG.info("started");
        return new CompletableFuture<String>()
                .completeOnTimeout("ok", 1, TimeUnit.SECONDS)
                .get();
    }

    public static String retriesWithBackoff() throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                if (attempt < 4) {
                    throw new IllegalStateException("not yet");
                }
                return "ok";
            } catch (IllegalStateException e) {
                Thread.sleep(100L << attempt);
            }
        }
    }

    public static String measuresTime() throws Exception {
        Instant started = Instant.now();
        long nanos = System.nanoTime();
        Thread.sleep(20);
        return ok(Duration.between(started, Instant.now()).toMillis() >= 20 && System.nanoTime() - nanos >= 20_000_000);
    }

    public static String hookLogsAndPoolLeft() throws Exception {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> LOG.info("bye")));
        return Executors.newFixedThreadPool(2).submit(() -> "ok").get();
    }
}
