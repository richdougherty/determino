package examples.threads;

/** Identity hash codes that threads ask for: of objects of their own, and of one that both have. */
public class HashesInThreads {
    private static void both(Runnable a, Runnable b) throws InterruptedException {
        Thread x = new Thread(a), y = new Thread(b);
        x.start();
        y.start();
        x.join();
        y.join();
    }

    /** One thread's new object, after both have used the lock, which is of the same class. */
    public static String afterALock() throws InterruptedException {
        Object lock = new Object();
        int[] hash = new int[1];
        both(
                () -> {
                    synchronized (lock) {
                        lock.notify();
                    }
                    hash[0] = new Object().hashCode();
                },
                () -> {
                    synchronized (lock) {
                        lock.notify();
                    }
                });
        return "" + hash[0];
    }

    /** One object's, asked for by both threads: the two are the same. */
    public static String ofOneObject() throws InterruptedException {
        Object shared = new Object();
        int[] hash = new int[2];
        both(() -> hash[0] = shared.hashCode(), () -> hash[1] = System.identityHashCode(shared));
        return hash[0] == hash[1] ? "" + hash[0] : hash[0] + " and " + hash[1];
    }
}
