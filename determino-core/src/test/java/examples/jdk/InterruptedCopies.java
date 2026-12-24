package examples.jdk;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A thread waiting inside a THREAD_SAFE copy (a take on an empty queue, a put on a full one, a contended
 * {@code lockInterruptibly}) that another thread interrupts: as on a JVM, it throws {@code InterruptedException} with
 * its interrupt status cleared. Each returns what the waiting thread {@code t} saw: whether the interrupt was there
 * before it called, then what the call did.
 */
public final class InterruptedCopies {
    private InterruptedCopies() {}

    private interface Wait {
        String run() throws InterruptedException;
    }

    private static volatile String seen;

    /** Starts {@code t} to wait as {@code wait} does, interrupts it, and returns what it saw. */
    private static String interrupt(Wait wait) throws InterruptedException {
        seen = "nothing";
        Thread t = new Thread(() -> {
            String before = "interrupt " + (Thread.currentThread().isInterrupted() ? "before" : "not before") + "; ";
            try {
                seen = before + "returned " + wait.run();
            } catch (InterruptedException e) {
                seen = before + "InterruptedException, interrupted=" + Thread.currentThread().isInterrupted();
            }
        }, "t");
        t.start();
        t.interrupt();
        t.join();
        return seen + "; main interrupted=" + Thread.currentThread().isInterrupted();
    }

    public static String take() throws InterruptedException {
        BlockingQueue<String> q = new LinkedBlockingQueue<>();
        return interrupt(q::take);
    }

    public static String putOnAFullQueue() throws InterruptedException {
        BlockingQueue<String> q = new ArrayBlockingQueue<>(1);
        q.put("full");
        return interrupt(() -> {
            q.put("more");
            return "put";
        });
    }

    public static String lockInterruptibly() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        try {
            return interrupt(() -> {
                lock.lockInterruptibly();
                lock.unlock();
                return "locked";
            });
        } finally {
            lock.unlock();
        }
    }
}
