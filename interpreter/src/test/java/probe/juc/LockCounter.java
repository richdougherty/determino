package probe.juc;

import java.util.concurrent.locks.ReentrantLock;

/** Two threads add one to a plain field under a ReentrantLock: 2. */
public class LockCounter {
    static int n;

    public static Object run() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        Runnable add = () -> {
            lock.lock();
            try {
                n++;
            } finally {
                lock.unlock();
            }
        };
        Thread a = new Thread(add), b = new Thread(add);
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + n;
    }
}
