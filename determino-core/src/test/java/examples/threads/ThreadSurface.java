package examples.threads;

import java.util.ArrayList;
import java.util.List;

/** What a program asks of its threads besides starting and joining them. */
public final class ThreadSurface {
    private ThreadSurface() {}

    public static String ask() throws InterruptedException {
        List<String> out = new ArrayList<>();
        Object lock = new Object();
        synchronized (lock) {
            out.add("holds=" + Thread.holdsLock(lock));
        }
        out.add("after=" + Thread.holdsLock(lock));
        List<String> caught = new ArrayList<>();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> caught.add(t.getName() + ":" + e.getMessage()));
        Thread t = new Thread(() -> {
            throw new IllegalStateException("boom");
        }, "worker");
        out.add("new=" + t.getState());
        t.start();
        t.join();
        out.add("ended=" + t.getState());
        out.add("caught=" + caught);
        Thread u = new Thread(() -> { }, "other");
        out.add("ids=" + Thread.currentThread().threadId() + "," + t.threadId() + "," + u.threadId());
        return String.join(" ", out);
    }

    /** A thread blocked on a monitor, one sleeping, one parked: as a monitoring tool would see them. */
    public static String states() throws InterruptedException {
        Object lock = new Object();
        Thread blocked = new Thread(() -> {
            synchronized (lock) {
                lock.hashCode();
            }
        });
        Thread sleeping = new Thread(() -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        Thread parked = new Thread(java.util.concurrent.locks.LockSupport::park);
        String s;
        synchronized (lock) {
            blocked.start();
            sleeping.start();
            parked.start();
            while (blocked.getState() == Thread.State.RUNNABLE || sleeping.getState() == Thread.State.RUNNABLE
                    || parked.getState() == Thread.State.RUNNABLE) {
                Thread.yield();
            }
            s = blocked.getState() + " " + sleeping.getState() + " " + parked.getState();
        }
        java.util.concurrent.locks.LockSupport.unpark(parked);
        blocked.join();
        sleeping.join();
        parked.join();
        return s;
    }

    /** Makes no thread: what {@link #madeThree} costs besides its threads. */
    public static String madeNone() {
        return String.valueOf(0);
    }

    /** Makes three threads and starts none. */
    public static String madeThree() {
        Thread a = new Thread();
        Thread b = new Thread();
        Thread c = new Thread();
        return String.valueOf(a == b || b == c ? 1 : 3);
    }

    /** A thread asks after the first one, which nothing in the program started, in each way there is. */
    public static String firstThread() throws InterruptedException {
        Thread main = Thread.currentThread();
        String[] seen = new String[1];
        Thread t = new Thread(() -> {
            String restart;
            try {
                main.start();
                restart = "started";
            } catch (IllegalThreadStateException e) {
                restart = "refused";
            }
            try {
                main.join(1);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            seen[0] = main.isAlive() + " " + main.getState() + " " + restart;
            java.util.concurrent.locks.LockSupport.unpark(main);
        });
        t.start();
        while (seen[0] == null) {
            java.util.concurrent.locks.LockSupport.park();
        }
        t.join();
        return seen[0];
    }
}
