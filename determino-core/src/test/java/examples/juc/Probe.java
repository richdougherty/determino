package examples.juc;

import java.util.concurrent.locks.ReentrantLock;

/** Checks that java.util.concurrent really runs inside the sandbox, contended. */
public final class Probe {
    public static String scenario(String unused) throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        boolean[] waited = {false};
        lock.lock();
        Thread t = new Thread(() -> {
            lock.lock(); // Must park: main holds it.
            waited[0] = true;
            lock.unlock();
        }, "t");
        t.start();
        Thread.sleep(10); // Let t block on the lock.
        String queued = "queued=" + lock.hasQueuedThreads();
        lock.unlock();
        t.join();
        return lock.getClass().getName() + " " + queued + " waited=" + waited[0];
    }
}
