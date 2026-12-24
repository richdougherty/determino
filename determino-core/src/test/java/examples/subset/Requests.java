package examples.subset;

/**
 * The scenarios of {@code ProgramSubsetTest}: a service over a cache (each with a race of its own) and the hook kinds
 * a program class treated other than UNDER_TEST still keeps (a thread it starts, a lock it waits on, a file it writes,
 * a loop that spins). The entry class, which stays UNDER_TEST.
 */
public final class Requests {
    private Requests() {}

    private static void both(Runnable a, Runnable b) throws InterruptedException {
        Thread ta = new Thread(a, "a");
        Thread tb = new Thread(b, "b");
        ta.start();
        tb.start();
        ta.join();
        tb.join();
    }

    /** Two requests at once for one key. */
    public static String twoRequests() throws InterruptedException {
        Service s = new Service();
        both(() -> s.handle("k"), () -> s.handle("k"));
        return s.counts();
    }

    /** Two requests one after the other on one thread, then one from another thread after a join. */
    public static String orderedRequests() throws InterruptedException {
        Service s = new Service();
        s.handle("k");
        Thread t = new Thread(() -> s.handle("k"), "a");
        t.start();
        t.join();
        return s.counts();
    }

    /** A worker that starts a thread of its own, and waits on a monitor for it ({@link Worker}). */
    public static String startsAndWaits() throws InterruptedException {
        Worker w = new Worker();
        Thread t = new Thread(() -> w.produce(1), "a");
        t.start();
        int got = w.startAndAwait();
        t.join();
        return "got=" + got;
    }

    /** A worker that writes a file and reads it back. */
    public static String writesAFile() throws Exception {
        return "read=" + new Worker().roundTrip("subset.txt", "hello");
    }

    /** A worker that spins until another thread sets a flag: in a class that takes no steps, it can't see it set. */
    public static String spins() throws InterruptedException {
        Worker w = new Worker();
        Thread t = new Thread(w::release, "a");
        t.start();
        w.spinUntilReleased();
        t.join();
        return "released";
    }

    /** As {@link #spins}, with {@code Thread.onSpinWait} in the loop. */
    public static String spinWaits() throws InterruptedException {
        Worker w = new Worker();
        Thread t = new Thread(w::release, "a");
        t.start();
        w.spinWaitUntilReleased();
        t.join();
        return "released";
    }
}
