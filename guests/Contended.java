import java.lang.management.*;
import java.util.concurrent.locks.LockSupport;

/** For how long a thread was blocked, and for how long it waited, in tenths of a second. */
public class Contended {
    static final ThreadMXBean BEAN = ManagementFactory.getThreadMXBean();
    static volatile boolean notified;

    static void tell(String what, Thread t) {
        ThreadInfo i = BEAN.getThreadInfo(t.getId());
        System.out.println(what + ": blocked " + tenths(i.getBlockedTime()) + ", waited " + tenths(i.getWaitedTime()));
    }

    static long tenths(long millis) {
        return millis < 0 ? millis : (millis + 30) / 100;
    }

    static Thread start(Runnable r) {
        Thread t = new Thread(r);
        t.setDaemon(true);
        t.start();
        return t;
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(BEAN.isThreadContentionMonitoringSupported() + " " + BEAN.isThreadContentionMonitoringEnabled());
        Thread me = Thread.currentThread();
        tell("not measured", me);
        BEAN.setThreadContentionMonitoringEnabled(true);
        System.out.println(BEAN.isThreadContentionMonitoringEnabled());
        sleep(200);
        tell("after a sleep", me);
        LockSupport.parkNanos(300_000_000);
        tell("after a park", me);

        Object lock = new Object();
        Thread waits;
        synchronized (lock) {
            waits = start(() -> {
                synchronized (lock) {
                    try {
                        while (!notified) lock.wait();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
                sleep(100_000);
            });
            sleep(400);
            tell("it is blocked", waits);
        }
        while (waits.getState() != Thread.State.WAITING) sleep(1);
        sleep(200);
        tell("it waits", waits);
        synchronized (lock) {
            notified = true;
            lock.notify();
            sleep(300);
            // Until it has the monitor again, both go on.
            tell("it is notified", waits);
        }
        while (waits.getState() != Thread.State.TIMED_WAITING) sleep(1);
        tell("it has the monitor again", waits);

        // Who began to wait before it was measured isn't measured.
        BEAN.setThreadContentionMonitoringEnabled(false);
        tell("not measured", waits);
        Thread sleeps = start(() -> {
            sleep(300);
            sleep(100_000);
        });
        sleep(100);
        BEAN.setThreadContentionMonitoringEnabled(true);
        tell("switched on in its sleep", sleeps);
        tell("what was before is forgotten", me);
        sleep(400);
        tell("its next sleep", sleeps);
    }
}
