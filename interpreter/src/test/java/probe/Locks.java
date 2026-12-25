package probe;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/** Locks and waiting: ReentrantLock, a Condition, park and unpark, wait and notify, a latch. */
public class Locks {
    static int counter;
    static boolean ready;
    static int handed;
    static volatile int turn;
    static final Object mon = new Object();
    static boolean flag;

    public static Object run() throws InterruptedException {
        StringBuilder out = new StringBuilder();
        ReentrantLock lock = new ReentrantLock();
        Runnable inc = () -> {
            for (int i = 0; i < 15; i++) {
                lock.lock();
                try {
                    counter++;
                } finally {
                    lock.unlock();
                }
            }
        };
        Thread a = new Thread(inc);
        Thread b = new Thread(inc);
        a.start();
        b.start();
        a.join();
        b.join();
        out.append(counter).append(' ').append(lock.isLocked()).append(' ');

        Condition cond = lock.newCondition();
        Thread waiter = new Thread(() -> {
            lock.lock();
            try {
                while (!ready) {
                    cond.awaitUninterruptibly();
                }
                handed = 42;
            } finally {
                lock.unlock();
            }
        });
        waiter.start();
        lock.lock();
        try {
            ready = true;
            cond.signal();
        } finally {
            lock.unlock();
        }
        waiter.join();
        out.append(handed).append(' ');

        Thread main = Thread.currentThread();
        int[] pings = new int[1];
        Thread ponger = new Thread(() -> {
            for (int i = 0; i < 5; i++) {
                while (turn != 1) {
                    LockSupport.park();
                }
                pings[0]++;
                turn = 0;
                LockSupport.unpark(main);
            }
        });
        ponger.start();
        for (int i = 0; i < 5; i++) {
            turn = 1;
            LockSupport.unpark(ponger);
            while (turn != 0) {
                LockSupport.park();
            }
        }
        ponger.join();
        out.append(pings[0]).append(' ');

        Thread notifier = new Thread(() -> {
            synchronized (mon) {
                flag = true;
                mon.notifyAll();
            }
        });
        synchronized (mon) {
            notifier.start();
            while (!flag) {
                mon.wait();
            }
        }
        notifier.join();
        out.append(flag).append(' ');

        CountDownLatch latch = new CountDownLatch(2);
        int[] done = new int[2];
        Thread l1 = new Thread(() -> {
            done[0] = 1;
            latch.countDown();
        });
        Thread l2 = new Thread(() -> {
            done[1] = 2;
            latch.countDown();
        });
        l1.start();
        l2.start();
        latch.await();
        out.append(done[0] + done[1]).append(latch.getCount());
        l1.join();
        l2.join();
        return out.toString();
    }
}
