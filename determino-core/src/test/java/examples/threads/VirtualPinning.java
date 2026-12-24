package examples.threads;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;

/** Virtual threads on a few carriers: what pins one (JDK 21's monitors), and what that does to the others. */
public final class VirtualPinning {
    private VirtualPinning() {}

    /**
     * Two consumers (one per carrier, with two processors) each take from a queue inside {@code synchronized}; a
     * third virtual thread fills the queue. On JDK 21 a consumer that started first blocks pinned to its carrier: with
     * both carriers pinned, the producer never runs. From JDK 24 (JEP 491) a blocked consumer gives its carrier up.
     */
    public static String consumersInSynchronized() throws InterruptedException {
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        List<String> got = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Object lock = new Object();
            threads.add(Thread.ofVirtual().name("consumer-" + i).start(() -> {
                synchronized (lock) {
                    try {
                        got.add(queue.take());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }));
        }
        threads.add(Thread.ofVirtual().name("producer").start(() -> {
            queue.add("a");
            queue.add("b");
        }));
        for (Thread t : threads) {
            t.join();
        }
        return "got " + got.size();
    }

    /** The same consumers, taking outside {@code synchronized}: nothing pins them, on any JDK. */
    public static String consumersUnpinned() throws InterruptedException {
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        List<Thread> threads = new ArrayList<>();
        int[] got = new int[1];
        for (int i = 0; i < 2; i++) {
            threads.add(Thread.ofVirtual().name("consumer-" + i).start(() -> {
                try {
                    String s = queue.take();
                    synchronized (got) {
                        got[0] += s.length();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        threads.add(Thread.ofVirtual().name("producer").start(() -> {
            queue.add("a");
            queue.add("b");
        }));
        for (Thread t : threads) {
            t.join();
        }
        return "got " + got[0];
    }

    /**
     * Two virtual threads wait in {@code Object.wait} on two carriers, a third notifies them. JDK 21 pins a waiting
     * virtual thread, but its scheduler adds a carrier for the while: nothing is stuck, on any JDK.
     */
    public static String waiters() throws InterruptedException {
        Object lock = new Object();
        boolean[] ready = new boolean[1];
        int[] woke = new int[1];
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            threads.add(Thread.ofVirtual().name("waiter-" + i).start(() -> {
                synchronized (lock) {
                    while (!ready[0]) {
                        try {
                            lock.wait();
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    woke[0]++;
                }
            }));
        }
        threads.add(Thread.ofVirtual().name("notifier").start(() -> {
            synchronized (lock) {
                ready[0] = true;
                lock.notifyAll();
            }
        }));
        for (Thread t : threads) {
            t.join();
        }
        return "woke " + woke[0];
    }

    /** For one carrier: the thread that has it first is done before the other begins, so who had it shows. */
    public static String oneCarrier() throws InterruptedException {
        int[] x = new int[1], seen = new int[1];
        Thread writer = Thread.ofVirtual().name("writer").start(() -> x[0] = 1);
        Thread reader = Thread.ofVirtual().name("reader").start(() -> seen[0] = x[0]);
        writer.join();
        reader.join();
        return "saw " + seen[0];
    }

    /** What a virtual thread says it is, from a builder and from the per-task executor; a platform thread's. */
    public static String isVirtual() throws Exception {
        boolean[] seen = new boolean[3];
        Thread.ofVirtual().start(() -> seen[0] = Thread.currentThread().isVirtual()).join();
        try (ExecutorService e = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> f = e.submit(() -> Thread.currentThread().isVirtual());
            seen[1] = f.get();
        }
        Thread p = Thread.ofPlatform().start(() -> seen[2] = Thread.currentThread().isVirtual());
        p.join();
        return "builder=" + seen[0] + " executor=" + seen[1] + " platform=" + seen[2] + " main=" + Thread.currentThread().isVirtual();
    }
}
