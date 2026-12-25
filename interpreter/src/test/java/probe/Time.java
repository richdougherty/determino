package probe;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** The clock is the run's own: a ten-second sleep takes ten seconds of its time and none of ours. */
public class Time {
    public static Object run() throws InterruptedException {
        long t0 = System.nanoTime();
        Thread.sleep(10_000);
        long slept = System.nanoTime() - t0;
        Object lock = new Object();
        long t1 = System.nanoTime();
        synchronized (lock) {
            lock.wait(250);
        }
        long waited = System.nanoTime() - t1;
        long t2 = System.nanoTime();
        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(40));
        long parked = System.nanoTime() - t2;
        return slept + " " + waited + " " + parked + " " + (System.currentTimeMillis() > 1_700_000_000_000L);
    }
}
