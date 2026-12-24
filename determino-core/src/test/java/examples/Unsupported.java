package examples;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Things the sandbox can't control yet. Each must fail clearly rather than run uncontrolled. */
public class Unsupported {
    public static void executor() {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        pool.shutdown();
    }

    /** A ReentrantLock: unsupported unless java.util.concurrent.locks has surrogates. */
    public static String lock() {
        java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        lock.lock();
        try {
            return "locked";
        } finally {
            lock.unlock();
        }
    }

    public static void swallowed() {
        try {
            Thread.enumerate(new Thread[4]);
        } catch (Throwable t) {
            System.out.println("caught " + t.getClass().getSimpleName());
        }
        System.out.println("carried on regardless");
    }

    /** Thread.getAllStackTraces and activeCount: every live guest thread; only the caller's own stack is filled in. */
    public static String allStackTraces() throws InterruptedException {
        Object lock = new Object();
        boolean[] released = new boolean[1];
        Thread other = new Thread(() -> {
            synchronized (lock) {
                while (!released[0]) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
        }, "other");
        other.start();
        java.util.Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
        StringBuilder sb = new StringBuilder("count=" + Thread.activeCount());
        for (java.util.Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
            boolean mine = java.util.Arrays.stream(e.getValue()).anyMatch(s -> s.getMethodName().equals("allStackTraces"));
            sb.append(' ').append(e.getKey().getName()).append(e.getValue().length == 0 ? ":empty" : mine ? ":own" : ":other");
        }
        synchronized (lock) {
            released[0] = true;
            lock.notifyAll();
        }
        other.join();
        return sb.toString();
    }

    public static void shutdownHook() {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("bye")));
    }

    public static void parallelStream() {
        List.of(1, 2, 3, 4, 5, 6, 7, 8).parallelStream().forEach(i -> System.out.println(i));
    }

    public static void blockInsideJdk() throws InterruptedException {
        new CountDownLatch(1).await();
    }

    /** A publisher on its default executor, the JDK's common pool: its subscriber runs there. */
    public static String publisher() throws InterruptedException {
        java.util.List<Integer> got = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        try (java.util.concurrent.SubmissionPublisher<Integer> p = new java.util.concurrent.SubmissionPublisher<>()) {
            p.subscribe(new java.util.concurrent.Flow.Subscriber<Integer>() {
                @Override
                public void onSubscribe(java.util.concurrent.Flow.Subscription s) {
                    s.request(Long.MAX_VALUE);
                }

                @Override
                public void onNext(Integer item) {
                    got.add(item);
                }

                @Override
                public void onError(Throwable t) {}

                @Override
                public void onComplete() {}
            });
            for (int i = 0; i < 3; i++) {
                p.submit(i);
            }
        }
        while (got.size() < 3) {
            Thread.sleep(10);
        }
        return "got " + got;
    }

    public static long unreviewedJdk() {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(42);
        return crc.getValue();
    }
}
