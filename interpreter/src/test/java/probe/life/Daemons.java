package probe.life;

/** Programs whose last thread but daemons returns: the JVM ends there (JLS 12.8), whatever the daemons are at. */
public class Daemons {
    static volatile int turns;
    static int plain;

    static void daemon(Runnable work) {
        Thread d = new Thread(work);
        d.setDaemon(true);
        d.start();
    }

    /** The daemon never ends. */
    public static Object goesRound() {
        daemon(() -> {
            while (true) {
                turns++;
            }
        });
        return "returned";
    }

    /** The daemon waits for something that never comes. */
    public static Object waits() throws Exception {
        Object lock = new Object();
        boolean[] there = new boolean[1];
        daemon(() -> {
            synchronized (lock) {
                there[0] = true;
                lock.notify();
                while (true) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        // it waits on
                    }
                }
            }
        });
        synchronized (lock) {
            while (!there[0]) {
                lock.wait();
            }
        }
        return "returned";
    }

    /** A daemon's child is a daemon too, unless told otherwise. */
    public static Object inherits() throws Exception {
        boolean[] child = new boolean[2];
        Thread d = new Thread(() -> {
            child[0] = new Thread(() -> { }).isDaemon();
            Thread t = new Thread(() -> { });
            t.setDaemon(false);
            child[1] = t.isDaemon();
        });
        d.setDaemon(true);
        d.start();
        d.join();
        return child[0] + " " + child[1];
    }

    /** The JVM waits for the other thread, which is no daemon and waits for ever; so does the daemon beside it. */
    public static Object otherIsStuck() {
        daemon(java.util.concurrent.locks.LockSupport::park);
        new Thread(java.util.concurrent.locks.LockSupport::park).start();
        return "returned";
    }

    /** The daemon throws, if the JVM lasts so long. */
    public static Object throwsIfThereIsTime() {
        daemon(() -> {
            turns++;
            throw new IllegalStateException("from the daemon");
        });
        return "returned";
    }

    /** The daemon started by the last thread but main, which ends after main. */
    public static Object anotherIsLast() {
        new Thread(() -> daemon(() -> {
            throw new IllegalStateException("from the daemon");
        })).start();
        return "returned";
    }
}
