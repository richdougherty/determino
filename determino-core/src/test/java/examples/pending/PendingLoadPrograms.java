package examples.pending;

/**
 * Single-threaded programs whose one answer any pending load must keep ({@code Sandbox.pendingLoads}), and shapes for
 * the window analysis: PendingLoadsTest.
 */
public final class PendingLoadPrograms {
    private PendingLoadPrograms() {}

    static final class Box {
        int x;
        int y;
    }

    /** A store to the same field through another reference (the same object): the load is read before it. */
    public static String aliasedStore() {
        Box a = new Box();
        Box b = a;
        int r = a.x;
        a.y = 1;
        b.x = 1;
        return String.valueOf(r);
    }

    /** A call that writes the field: the load is read before the call. */
    public static String callBetween() {
        Box a = new Box();
        int r = a.x;
        a.y = 1;
        write(a);
        return String.valueOf(r);
    }

    static void write(Box b) {
        b.x = 1;
    }

    /**
     * A store in the window throws (a null receiver) after the load was left pending: the load is never read, and
     * the next issue at its site drops it, so the second call reads as usual.
     */
    public static String exceptionInTheWindow() {
        Box b = new Box();
        b.x = 5;
        int sum = 0;
        for (int i = 0; i < 2; i++) {
            try {
                sum += load(b, i == 0 ? null : b);
            } catch (NullPointerException e) {
                sum += 100;
            }
        }
        return String.valueOf(sum);
    }

    static int load(Box b, Box target) {
        int r = b.x;
        target.y = 1;
        return r;
    }

    /** Shapes for the window analysis. */
    static int branch(Box b, boolean c) {
        int r = b.x;
        b.y = 1;
        if (c) {
            b.y = 2;
        }
        return r;
    }

    static int noStore(Box b) {
        int r = b.x;
        int t = b.y + 1;
        return r + t;
    }

    static int usedAtOnce(Box b) {
        b.y = b.x;
        b.y = 3;
        return b.y;
    }

    static int guarded(Box b) {
        try {
            int r = b.x;
            b.y = 1;
            return r;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    static long wide(Box b, long l) {
        int r = b.x;
        b.y = 1;
        l = l + 1; // Another local, two slots: passed.
        return r + l;
    }
}
