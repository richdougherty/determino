package examples.interrupts;

import java.util.concurrent.locks.LockSupport;

/** Small checks of interrupt semantics, each returning what happened. */
public final class Semantics {
    private Semantics() {}

    /** An interrupted sleeper throws, with its status cleared. */
    public static String sleepInterrupted() throws InterruptedException {
        String[] seen = new String[1];
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(10_000);
                seen[0] = "slept";
            } catch (InterruptedException e) {
                seen[0] = "interrupted, status " + Thread.currentThread().isInterrupted();
            }
        });
        t.start();
        Thread.sleep(5);
        t.interrupt();
        t.join();
        return seen[0];
    }

    /** park returns when interrupted, leaving the status set. */
    public static String parkInterrupted() throws InterruptedException {
        String[] seen = new String[1];
        Thread t = new Thread(() -> {
            LockSupport.park();
            seen[0] = "returned, status " + Thread.interrupted();
        });
        t.start();
        Thread.sleep(5);
        t.interrupt();
        t.join();
        return seen[0];
    }

    /** Interrupting a thread before it starts: its first blocking call throws at once. */
    public static String interruptedBeforeStart() throws InterruptedException {
        String[] seen = new String[1];
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(10_000);
                seen[0] = "slept";
            } catch (InterruptedException e) {
                seen[0] = "interrupted at once";
            }
        });
        t.interrupt();
        t.start();
        t.join();
        return seen[0];
    }

    /** Thread.interrupted() reports and clears; isInterrupted() only reports. */
    public static String statusChecks() {
        Thread.currentThread().interrupt();
        boolean a = Thread.currentThread().isInterrupted();
        boolean b = Thread.currentThread().isInterrupted();
        boolean c = Thread.interrupted();
        boolean d = Thread.interrupted();
        return a + " " + b + " " + c + " " + d;
    }

    /**
     * JLS 17.2.4: a notification is not lost to an interrupt. One waiter, notified and interrupted
     * together, must either return normally (with the interrupt pending) or, if it throws, the
     * notification must reach another waiter. Here there is one notify and one token: the token
     * must be taken.
     */
    public static String notifiedAndInterrupted() throws InterruptedException {
        Object lock = new Object();
        boolean[] token = {false};
        String[] seen = new String[1];
        Thread waiter = new Thread(() -> {
            synchronized (lock) {
                try {
                    while (!token[0]) {
                        lock.wait();
                    }
                    seen[0] = "took the token, interrupt pending " + Thread.currentThread().isInterrupted();
                } catch (InterruptedException e) {
                    seen[0] = token[0] ? "LOST the notification" : "interrupted before notified";
                }
            }
        }, "waiter");
        waiter.start();
        Thread.sleep(5); // The waiter is waiting.
        synchronized (lock) {
            token[0] = true;
            lock.notify();
            waiter.interrupt(); // Notified and interrupted, before it can run.
        }
        waiter.join();
        return seen[0];
    }
}
