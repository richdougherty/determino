package examples.juc;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Cancellable locking with lockInterruptibly(). Run with injected interrupts: a thread may be
 * interrupted while waiting for the lock, and must then neither do the work nor unlock a lock it
 * never got.
 */
public final class LockInterruptibly {
    public enum Bug {
        NONE,
        /** lockInterruptibly() inside the try: if it's interrupted, finally unlocks a lock it doesn't hold. */
        LOCK_INSIDE_TRY,
        /** Catches the InterruptedException and goes ahead with the work, unlocked. */
        IGNORE_AND_PROCEED
    }

    private static int inside;
    private static int maxInside;

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        ReentrantLock lock = new ReentrantLock();
        StringBuffer problems = new StringBuffer();
        Runnable worker = () -> {
            try {
                work(b, lock);
            } catch (InterruptedException e) {
                // Cancelled: fine.
            } catch (IllegalMonitorStateException e) {
                problems.append("IllegalMonitorStateException ");
            }
        };
        Thread[] threads = {new Thread(worker, "t1"), new Thread(worker, "t2"), new Thread(worker, "t3")};
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            while (true) {
                try {
                    t.join();
                    break;
                } catch (InterruptedException e) {
                    // main isn't cancellable here.
                }
            }
        }
        return problems.length() > 0 ? problems.toString().trim() : maxInside > 1 ? "overlap" : "ok";
    }

    private static void work(Bug bug, ReentrantLock lock) throws InterruptedException {
        switch (bug) {
            case LOCK_INSIDE_TRY -> {
                try {
                    lock.lockInterruptibly();
                    critical();
                } finally {
                    lock.unlock();
                }
            }
            case IGNORE_AND_PROCEED -> {
                boolean locked = false;
                try {
                    lock.lockInterruptibly();
                    locked = true;
                } catch (InterruptedException e) {
                    // Bug: carry on anyway.
                }
                try {
                    critical();
                } finally {
                    if (locked) {
                        lock.unlock();
                    }
                }
            }
            default -> {
                lock.lockInterruptibly();
                try {
                    critical();
                } finally {
                    lock.unlock();
                }
            }
        }
    }

    private static void critical() {
        inside++;
        maxInside = Math.max(maxInside, inside);
        Thread.yield();
        inside--;
    }
}
