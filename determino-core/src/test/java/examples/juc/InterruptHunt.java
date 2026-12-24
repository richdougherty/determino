package examples.juc;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Do the JDK's blocking primitives keep their promises when interrupted? Worker threads use each
 * one correctly, retrying any operation that throws {@code InterruptedException} (which, by
 * contract, means it didn't happen), while interrupts arrive from outside
 * ({@code injectInterruptsOn}). Each scenario checks an invariant that doesn't depend on timing.
 */
public final class InterruptHunt {
    private InterruptHunt() {}

    interface Op {
        void run() throws InterruptedException;
    }

    /** Runs {@code op} until it completes without being interrupted. */
    static void retrying(Op op) {
        while (true) {
            try {
                op.run();
                return;
            } catch (InterruptedException e) {
                if (skipOnInterrupt) {
                    return;
                }
                // Didn't happen: try again.
            }
        }
    }

    interface Take {
        Integer take() throws InterruptedException;
    }

    static Integer retryingTake(Take t) {
        while (true) {
            try {
                return t.take();
            } catch (InterruptedException e) {
                // Didn't happen: try again.
            }
        }
    }

    static BlockingQueue<Integer> queue(String which) {
        return switch (which) {
            case "LinkedBlockingQueue" -> new LinkedBlockingQueue<>(2);
            case "LinkedBlockingDeque" -> new LinkedBlockingDeque<>(2);
            case "ArrayBlockingQueue" -> new ArrayBlockingQueue<>(2);
            case "SynchronousQueue" -> new SynchronousQueue<>();
            case "LinkedTransferQueue" -> new LinkedTransferQueue<>();
            case "PriorityBlockingQueue" -> new PriorityBlockingQueue<>();
            default -> null;
        };
    }

    /** Set by the "_NO_RETRY" scenarios: an interrupted operation is skipped, not retried (broken). */
    private static boolean skipOnInterrupt;

    public static String scenario(String which) throws Exception {
        skipOnInterrupt = which.endsWith("_NO_RETRY");
        which = which.replace("_NO_RETRY", "");
        BlockingQueue<Integer> q = queue(which);
        if (q != null) {
            return handoff(q);
        }
        return switch (which) {
            case "Semaphore" -> semaphore();
            case "CountDownLatch" -> latch();
            case "ThreadPoolExecutor" -> pool();
            case "FutureTask" -> future();
            case "CancelLeak" -> cancelLeak();
            case "ShutdownNow" -> shutdownNow();
            default -> throw new IllegalArgumentException(which);
        };
    }

    /** A producer puts 1..4, a consumer takes four: exactly those, in order. */
    static String handoff(BlockingQueue<Integer> q) throws InterruptedException {
        List<Integer> got = new ArrayList<>();
        Thread producer = new Thread(() -> {
            for (int i = 1; i <= 4; i++) {
                int v = i;
                retrying(() -> q.put(v));
            }
        }, "producer");
        Thread consumer = new Thread(() -> {
            for (int i = 0; i < 4; i++) {
                got.add(retryingTake(q::take));
            }
        }, "consumer");
        producer.start();
        consumer.start();
        producer.join();
        consumer.join();
        return got.equals(List.of(1, 2, 3, 4)) && q.isEmpty() ? "ok" : "got " + got + " left " + q;
    }

    /** Workers take a permit, use it, give it back: all permits are there at the end. */
    static String semaphore() throws InterruptedException {
        Semaphore s = new Semaphore(1);
        AtomicInteger inside = new AtomicInteger();
        boolean[] overlap = {false};
        Thread[] ts = new Thread[2];
        for (int t = 0; t < ts.length; t++) {
            ts[t] = new Thread(() -> {
                for (int i = 0; i < 2; i++) {
                    retrying(s::acquire);
                    if (inside.incrementAndGet() > 1) {
                        overlap[0] = true;
                    }
                    inside.decrementAndGet();
                    s.release();
                }
            }, "worker" + t);
            ts[t].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        return s.availablePermits() == 1 && !overlap[0] ? "ok" : "permits " + s.availablePermits() + (overlap[0] ? " overlap" : "");
    }

    /** Workers await a latch the main thread opens: all get through. */
    static String latch() throws InterruptedException {
        CountDownLatch open = new CountDownLatch(1);
        AtomicInteger through = new AtomicInteger();
        Thread[] ts = new Thread[2];
        for (int t = 0; t < ts.length; t++) {
            ts[t] = new Thread(() -> {
                retrying(open::await);
                through.incrementAndGet();
            }, "worker" + t);
            ts[t].start();
        }
        open.countDown();
        for (Thread t : ts) {
            t.join();
        }
        return through.get() == ts.length ? "ok" : "through " + through.get();
    }

    /** A pool runs every task submitted, though its workers get interrupted while idle. */
    static String pool() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        AtomicInteger ran = new AtomicInteger();
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            fs.add(pool.submit(ran::incrementAndGet));
        }
        for (Future<?> f : fs) {
            f.get();
        }
        pool.shutdown();
        boolean terminated = pool.awaitTermination(1, TimeUnit.MINUTES);
        return ran.get() == 4 && terminated ? "ok" : "ran " + ran.get() + " terminated " + terminated;
    }

    /** A worker waits on a FutureTask's result, retrying get() when interrupted: it gets the value. */
    static String future() throws InterruptedException {
        java.util.concurrent.FutureTask<Integer> task = new java.util.concurrent.FutureTask<>(() -> 42);
        Integer[] got = new Integer[1];
        Thread waiter = new Thread(() -> {
            while (true) {
                try {
                    got[0] = task.get();
                    return;
                } catch (InterruptedException e) {
                    // Try again.
                } catch (java.util.concurrent.ExecutionException e) {
                    throw new IllegalStateException(e);
                }
            }
        }, "waiter");
        waiter.start();
        Thread runner = new Thread(task, "runner");
        runner.start();
        waiter.join();
        runner.join();
        return Integer.valueOf(42).equals(got[0]) ? "ok" : "got " + got[0];
    }

    /**
     * A single-thread pool runs a sleeping task, which another thread cancels with
     * {@code cancel(true)}, then a second task. The cancellation's interrupt must not leak into the
     * second task, nor be lost from the first while it still runs.
     */
    static String cancelLeak() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> first = pool.submit(() -> {
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                // Cancelled: stop.
            }
        });
        boolean[] secondSawInterrupt = new boolean[1];
        Future<?> second = pool.submit(() -> {
            secondSawInterrupt[0] = Thread.currentThread().isInterrupted();
        });
        Thread canceller = new Thread(() -> first.cancel(true), "canceller");
        canceller.start();
        canceller.join();
        second.get();
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        return secondSawInterrupt[0] ? "interrupt leaked into the next task" : "ok";
    }

    /**
     * Tasks are submitted to a pool that is shut down with {@code shutdownNow} part way through:
     * every task either ran or was handed back, exactly once.
     */
    static String shutdownNow() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        int n = 5;
        AtomicInteger[] ran = new AtomicInteger[n];
        List<Runnable> tasks = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            AtomicInteger r = ran[i] = new AtomicInteger();
            tasks.add(r::incrementAndGet);
        }
        for (Runnable t : tasks) {
            pool.execute(t);
        }
        List<Runnable> returned = pool.shutdownNow();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        StringBuilder wrong = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int times = ran[i].get() + (returned.contains(tasks.get(i)) ? 1 : 0);
            if (times != 1) {
                wrong.append(" task").append(i).append(" ran ").append(ran[i].get()).append(returned.contains(tasks.get(i)) ? " and was returned" : "");
            }
        }
        return wrong.length() == 0 ? "ok" : wrong.toString().trim();
    }
}
