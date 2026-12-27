import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/** What a JVM tells of its threads: what each waits for, who has it, what each holds, and who waits in a circle. */
public class Dumps {
    static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    static final Object A = new Object();
    static final StringBuilder B = new StringBuilder();
    static final ReentrantLock LOCK = new ReentrantLock();
    static final ReentrantLock OTHER = new ReentrantLock();

    static synchronized void enters() {
        synchronized (A) {
        }
    }

    static void waits() throws InterruptedException {
        synchronized (A) {
            synchronized (B) {
                synchronized (A) {
                    B.wait();
                }
            }
        }
    }

    static Thread begin(String name, Runs what) {
        Thread t = new Thread(() -> {
            try {
                what.run();
            } catch (InterruptedException e) {
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    interface Runs {
        void run() throws InterruptedException;
    }

    /** As soon as it waits so. */
    static ThreadInfo[] when(Thread t, Thread.State state) throws InterruptedException {
        while (t.getState() != state) Thread.sleep(1);
        Thread.sleep(20);
        long[] ids = {t.threadId()};
        return new ThreadInfo[] {
            THREADS.getThreadInfo(ids[0]), THREADS.getThreadInfo(ids[0], 3), THREADS.getThreadInfo(ids, true, true)[0]
        };
    }

    static void tell(ThreadInfo[] all) {
        for (ThreadInfo i : all) {
            LockInfo lock = i.getLockInfo();
            System.out.println(i.getThreadName() + " " + i.getThreadState() + " for " + (lock == null ? null : lock.getClassName())
                    + " of " + i.getLockOwnerName() + " blocked " + i.getBlockedCount() + "/" + i.getBlockedTime()
                    + " waited " + i.getWaitedCount() + "/" + i.getWaitedTime() + " daemon " + i.isDaemon()
                    + " native " + i.isInNative() + " suspended " + i.isSuspended() + " frames " + Math.min(4, i.getStackTrace().length)
                    + (i.getLockOwnerId() == Thread.currentThread().threadId() ? " mine" : ""));
            for (StackTraceElement e : i.getStackTrace()) {
                if (i.getStackTrace().length > 3 && e.getClassName().matches("Dumps(\\$Runs)?")) System.out.println("  at " + e.getMethodName().replaceAll("\\d+", "N"));
            }
            for (MonitorInfo m : i.getLockedMonitors()) {
                System.out.println("  has " + m.getClassName() + " at " + m.getLockedStackDepth() + " "
                        + m.getLockedStackFrame().getMethodName());
            }
            for (LockInfo l : i.getLockedSynchronizers()) System.out.println("  has " + l.getClassName());
        }
    }

    static String names(long[] ids) {
        if (ids == null) return "nobody";
        return Arrays.toString(Arrays.stream(ids).mapToObj(i -> THREADS.getThreadInfo(i).getThreadName()).toArray());
    }

    static void circles() {
        System.out.println(names(THREADS.findMonitorDeadlockedThreads()) + " " + names(THREADS.findDeadlockedThreads()));
    }

    public static void main(String[] args) throws Exception {
        System.out.println(THREADS.isObjectMonitorUsageSupported() + " " + THREADS.isSynchronizerUsageSupported() + " "
                + THREADS.isThreadContentionMonitoringEnabled());
        Thread waiter = begin("waiter", Dumps::waits);
        tell(when(waiter, Thread.State.WAITING));
        Thread enterer = begin("enterer", Dumps::enters);
        tell(when(enterer, Thread.State.BLOCKED));
        Thread parker = begin("parker", () -> LockSupport.park(B));
        tell(when(parker, Thread.State.WAITING));
        Thread timed = begin("timed", () -> LockSupport.parkNanos(1L << 60));
        tell(when(timed, Thread.State.TIMED_WAITING));
        Thread sleeper = begin("sleeper", () -> Thread.sleep(1L << 40));
        tell(when(sleeper, Thread.State.TIMED_WAITING));
        LOCK.lock();
        Thread locker = begin("locker", () -> {
            OTHER.lock();
            LOCK.lock();
        });
        tell(when(locker, Thread.State.WAITING));
        circles();

        // Told to go on while the monitor is taken: it is blocked then.
        synchronized (B) {
            B.notify();
            tell(when(waiter, Thread.State.BLOCKED));
        }
        waiter.join();
        enterer.join();

        CountDownLatch both = new CountDownLatch(2);
        Thread one = begin("one", () -> {
            synchronized (A) {
                both.countDown();
                both.await();
                synchronized (B) {
                }
            }
        });
        Thread two = begin("two", () -> {
            synchronized (B) {
                both.countDown();
                both.await();
                synchronized (A) {
                }
            }
        });
        when(one, Thread.State.BLOCKED);
        when(two, Thread.State.BLOCKED);
        Thread outside = begin("outside", Dumps::enters);
        when(outside, Thread.State.BLOCKED);
        circles();

        LOCK.unlock();
        locker.join();
        ReentrantLock c = new ReentrantLock();
        ReentrantLock d = new ReentrantLock();
        CountDownLatch others = new CountDownLatch(2);
        Thread three = begin("three", () -> {
            c.lock();
            others.countDown();
            others.await();
            d.lock();
        });
        Thread four = begin("four", () -> {
            d.lock();
            others.countDown();
            others.await();
            c.lock();
        });
        when(three, Thread.State.WAITING);
        when(four, Thread.State.WAITING);
        circles();

        System.out.println(THREADS.getThreadInfo(1L << 40) + " " + THREADS.getThreadInfo(locker.threadId()) + " "
                + THREADS.getThreadInfo(new long[] {1, 1L << 40})[1]);
        int found = 0;
        for (ThreadInfo i : THREADS.dumpAllThreads(false, false, 2)) {
            if (i.getStackTrace().length <= 2) found += "one two three four outside main".contains(i.getThreadName()) ? 1 : 0;
        }
        System.out.println(found);
        ThreadInfo main = THREADS.getThreadInfo(new long[] {Thread.currentThread().threadId()}, true, true)[0];
        System.out.println(main.getThreadState() + " " + main.getLockInfo() + " " + main.getStackTrace()[main.getStackTrace().length - 1]);

        int peak = THREADS.getPeakThreadCount();
        int now = THREADS.getThreadCount();
        Thread[] more = new Thread[5];
        CountDownLatch done = new CountDownLatch(1);
        for (int i = 0; i < 5; i++) more[i] = begin("more", done::await);
        System.out.println(THREADS.getThreadCount() - now);
        done.countDown();
        for (Thread t : more) t.join();
        System.out.println(THREADS.getPeakThreadCount() >= Math.max(peak, now + 5));
        while (THREADS.getThreadCount() != now) Thread.sleep(1);
        THREADS.resetPeakThreadCount();
        System.out.println(THREADS.getPeakThreadCount() - now);
    }
}
