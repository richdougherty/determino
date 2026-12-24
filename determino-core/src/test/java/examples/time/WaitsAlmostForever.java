package examples.time;

import java.util.concurrent.locks.LockSupport;

/** Waits with the longest timeouts there are; each wait should end only when what it waits for happens. */
public class WaitsAlmostForever {
    static final Object lock = new Object();
    static boolean ready;

    public static void main(String[] args) throws InterruptedException {
        Thread main = Thread.currentThread();
        Thread t = new Thread(() -> {
            Thread.yield();
            synchronized (lock) {
                ready = true;
                lock.notifyAll();
            }
            Thread.yield();
            LockSupport.unpark(main);
        });
        t.start();
        synchronized (lock) {
            lock.wait(Long.MAX_VALUE);
            System.out.println("waited: ready " + ready);
        }
        long before = System.nanoTime();
        LockSupport.parkNanos(Long.MAX_VALUE);
        System.out.println("parked: time passed " + (System.nanoTime() != before && System.nanoTime() - before > 1_000_000_000L));
        t.join(Long.MAX_VALUE);
        System.out.println("joined: alive " + t.isAlive());
    }
}
