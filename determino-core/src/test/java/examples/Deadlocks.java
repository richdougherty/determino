package examples;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Ways to wait for ever, for what the outcome says of them. */
public class Deadlocks {
    public static void locks() throws InterruptedException {
        ReentrantLock a = new ReentrantLock(), b = new ReentrantLock(true);
        CountDownLatch bothIn = new CountDownLatch(2);
        Thread t = new Thread(() -> {
            b.lock();
            bothIn.countDown();
            await(bothIn);
            a.lock();
        }, "second");
        t.start();
        a.lock();
        bothIn.countDown();
        await(bothIn);
        b.lock();
    }

    public static void monitors() {
        Object a = new Object(), b = new Object();
        CountDownLatch bothIn = new CountDownLatch(2);
        new Thread(() -> {
            synchronized (b) {
                bothIn.countDown();
                await(bothIn);
                synchronized (a) {
                    System.out.println("both");
                }
            }
        }, "second").start();
        synchronized (a) {
            bothIn.countDown();
            await(bothIn);
            synchronized (b) {
                System.out.println("both");
            }
        }
    }

    public static void latch() throws InterruptedException {
        new CountDownLatch(1).await();
    }

    public static void condition() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        lock.newCondition().await();
    }

    public static void readLockUnderWriteLock() throws InterruptedException {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        lock.writeLock().lock();
        Thread t = new Thread(() -> lock.readLock().lock(), "reader");
        t.start();
        t.join();
    }

    public static void park() {
        LockSupport.park();
    }

    private static void await(CountDownLatch l) {
        try {
            l.await();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
