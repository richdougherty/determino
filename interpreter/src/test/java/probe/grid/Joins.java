package probe.grid;

/** A join, an interrupt of the joiner and the end of the joined thread, in whatever order. */
public class Joins {
    static volatile int x;

    /** What a join says: that it returned or threw, whether the joiner is interrupted after, and, if it threw, whether the other is still alive. */
    static String join(Thread t) {
        try {
            t.join();
            return "returned" + (Thread.currentThread().isInterrupted() ? " interrupted" : "");
        } catch (InterruptedException e) {
            return "threw" + (Thread.currentThread().isInterrupted() ? " interrupted" : "") + (t.isAlive() ? " alive" : "");
        }
    }

    public static Object interruptedBefore() {
        Thread ends = new Thread(() -> { });
        Thread.currentThread().interrupt();
        ends.start();
        return join(ends);
    }

    public static Object byAThird() {
        Thread main = Thread.currentThread();
        Thread ends = new Thread(() -> x = 1), interrupts = new Thread(main::interrupt);
        ends.start();
        interrupts.start();
        return join(ends) + ", " + x;
    }

    public static Object byTheJoined() {
        Thread main = Thread.currentThread();
        Thread ends = new Thread(() -> {
            x = 1;
            main.interrupt();
            x = 2;
        });
        ends.start();
        return join(ends) + ", " + x;
    }

    public static Object threeInARow() {
        Thread main = Thread.currentThread();
        Thread ends = new Thread(() -> { }), interrupts = new Thread(main::interrupt);
        ends.start();
        interrupts.start();
        return join(ends) + ", " + join(ends) + ", " + join(interrupts);
    }

    /** Two join one, and one of them is interrupted. */
    public static Object twoJoiners() throws Exception {
        String[] other = new String[1];
        Thread ends = new Thread(() -> x = 1), joins = new Thread(() -> other[0] = join(ends));
        ends.start();
        joins.start();
        joins.interrupt();
        String mine = join(ends);
        joins.join();
        return mine + ", " + other[0];
    }

    public static Object oneJoinsAnother() throws Exception {
        Thread ends = new Thread(() -> { }), joins = new Thread(() -> x = join(ends).equals("returned") ? 1 : 2);
        Thread.currentThread().interrupt();
        ends.start();
        joins.start();
        String mine = join(joins);
        Thread.interrupted();
        joins.join();
        return mine + ", " + x;
    }

    public static Object notYetStarted() {
        Thread later = new Thread(() -> { }), starts = new Thread(later::start);
        starts.start();
        Thread.currentThread().interrupt();
        return join(later);
    }
}
