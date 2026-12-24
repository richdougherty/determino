package examples.timing;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Thin wrappers over sleep, wait, join and park, used by ordinary programs that don't bring the JDK's concurrency
 * inside: each should be what it wraps, in the run's time.
 */
public final class Wrappers {
    private Wrappers() {}

    /** {@code TimeUnit.X.sleep}, a zero and a negative one (which don't sleep), and the time each takes. */
    public static String timeUnitSleep() throws InterruptedException {
        long t0 = System.nanoTime();
        TimeUnit.MILLISECONDS.sleep(300);
        long t1 = System.nanoTime();
        TimeUnit.SECONDS.sleep(2);
        long t2 = System.nanoTime();
        TimeUnit.MICROSECONDS.sleep(1500);
        TimeUnit.NANOSECONDS.sleep(0);
        TimeUnit.DAYS.sleep(-1);
        long t3 = System.nanoTime();
        return "slept " + (t1 - t0) / 1_000_000 + " " + (t2 - t1) / 1_000_000 + " " + (t3 - t2) / 1_000_000;
    }

    /** {@code TimeUnit.timedWait}: times out, then a notify ends it early; a non-positive timeout doesn't wait. */
    public static String timedWait() throws InterruptedException {
        Object lock = new Object();
        boolean[] done = {false};
        long t0 = System.nanoTime();
        synchronized (lock) {
            TimeUnit.MILLISECONDS.timedWait(lock, 100);
        }
        long t1 = System.nanoTime();
        TimeUnit.SECONDS.timedWait(lock, 0); // Not even its monitor is asked for.
        Thread notifier = new Thread(() -> {
            synchronized (lock) {
                done[0] = true;
                lock.notifyAll();
            }
        });
        notifier.start();
        synchronized (lock) {
            while (!done[0]) {
                TimeUnit.HOURS.timedWait(lock, 1);
            }
        }
        notifier.join();
        return "waited " + (t1 - t0) / 1_000_000 + " notified";
    }

    /** {@code TimeUnit.timedJoin}: times out on a sleeper, then joins it. */
    public static String timedJoin() throws InterruptedException {
        Thread sleeper = new Thread(() -> {
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        sleeper.start();
        TimeUnit.MILLISECONDS.timedJoin(sleeper, 10);
        boolean alive = sleeper.isAlive();
        TimeUnit.SECONDS.timedJoin(sleeper, 5);
        return "alive=" + alive + " then=" + sleeper.isAlive();
    }

    /** A sleeping thread interrupted in {@code TimeUnit.sleep}. */
    public static String interruptedTimeUnitSleep() throws InterruptedException {
        String[] seen = {"none"};
        Thread sleeper = new Thread(() -> {
            try {
                TimeUnit.MINUTES.sleep(1);
                seen[0] = "slept";
            } catch (InterruptedException e) {
                seen[0] = "interrupted";
            }
        });
        sleeper.start();
        sleeper.interrupt();
        sleeper.join();
        return seen[0];
    }

    /** The other common wrappers: Duration sleeps and joins, wait with nanos, parkNanos with a blocker, a builder's thread. */
    public static String others() throws InterruptedException {
        long t0 = System.nanoTime();
        Thread.sleep(Duration.ofMillis(50));
        Object lock = new Object();
        synchronized (lock) {
            lock.wait(10, 500);
        }
        LockSupport.parkNanos(lock, 20_000_000L);
        Thread t = Thread.ofPlatform().name("built").start(() -> {});
        boolean joined = t.join(Duration.ofSeconds(1));
        long t1 = System.nanoTime();
        return "joined=" + joined + " name=" + t.getName() + " took>=" + ((t1 - t0) / 1_000_000 >= 80);
    }
}
