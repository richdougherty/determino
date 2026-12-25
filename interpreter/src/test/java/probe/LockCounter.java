package probe;

import java.util.concurrent.locks.ReentrantLock;

/** Two threads add one to a plain field under a ReentrantLock: always 2. */
public class LockCounter {
    static int n;

    public static Object run() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        Runnable add = () -> {
            lock.lock();
            try {
                n = n + 1;
            } finally {
                lock.unlock();
            }
        };
        Thread a = new Thread(add), b = new Thread(add);
        a.start();
        b.start();
        a.join();
        b.join();
        return String.valueOf(n);
    }
}
