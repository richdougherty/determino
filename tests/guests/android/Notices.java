/** Who is notified waits on until the monitor is free, and then one wakes after the other; an interrupt is heard all the same. */
public class Notices {
    static final Object M = new Object();
    /** Where either may be first, what they say is kept and told in the order of their names. */
    static java.util.TreeSet<String> kept;

    static void tells(String s) {
        if (kept == null) System.out.println(s);
        else kept.add(s);
    }

    interface Part {
        void run() throws Exception;
    }

    static void says(String name, Part p) {
        try {
            p.run();
            System.out.println(name + ": fine");
        } catch (Exception e) {
            System.out.println(name + ": " + e);
        }
    }

    static Thread waiter(String name, long millis) {
        Thread t = new Thread(() -> {
            synchronized (M) {
                try {
                    M.wait(millis);
                    tells(name + " woke, interrupted: " + Thread.currentThread().isInterrupted());
                } catch (InterruptedException e) {
                    tells(name + " threw " + e + ", " + Thread.currentThread().isInterrupted());
                }
            }
        });
        t.start();
        Thread.State s = millis == 0 ? Thread.State.WAITING : Thread.State.TIMED_WAITING;
        while (t.getState() != s) Thread.yield();
        return t;
    }

    static void ends(Thread... all) throws Exception {
        for (Thread t : all) t.join();
    }

    public static void main(String[] args) throws Exception {
        says("wait without it", () -> new Object().wait());
        says("wait without it, and no such time", () -> new Object().wait(-1));
        says("notify without it", () -> new Object().notify());
        says("notifyAll without it", () -> new Object().notifyAll());
        long[][] times = {{-1, 0}, {1, -1}, {1, 1_000_000}, {-5, 7}, {0, 1}, {1, 0}, {1, 999_999}, {0, 999_999}};
        for (long[] t : times) {
            says("wait " + t[0] + " " + t[1], () -> { synchronized (M) { M.wait(t[0], (int) t[1]); } });
        }
        Thread.currentThread().interrupt();
        says("interrupted before", () -> { synchronized (M) { M.wait(Long.MAX_VALUE, 5); } });
        System.out.println(Thread.currentThread().isInterrupted());

        // All at once: in the order in which they came.
        Thread[] all = {waiter("a", 0), waiter("b", 1_000_000), waiter("c", 0)};
        synchronized (M) {
            M.notifyAll();
            for (Thread t : all) System.out.println(t.getState());
        }
        ends(all);
        // One by one: the last that was notified wakes first.
        all = new Thread[] {waiter("d", 0), waiter("e", 0), waiter("f", 0)};
        synchronized (M) {
            for (Thread t : all) M.notify();
        }
        ends(all);
        // An interrupt doesn't wait for that, but for the monitor.
        kept = new java.util.TreeSet<>();
        Thread[] some = {waiter("g", 0), waiter("h", 0)};
        synchronized (M) {
            M.notify();
            some[1].interrupt();
            while (some[1].getState() != Thread.State.BLOCKED) Thread.yield();
            System.out.println(some[0].getState() + " " + some[1].getState());
        }
        ends(some);
        System.out.println(kept);
        kept = null;
        // Held more than once, it is let go for good by a wait, and had as often afterwards.
        Thread w = waiter("i", 0);
        synchronized (M) {
            synchronized (M) {
                M.notify();
                M.wait(30);
                System.out.println("held: " + Thread.holdsLock(M));
            }
            System.out.println("still held: " + Thread.holdsLock(M));
        }
        ends(w);
    }
}
