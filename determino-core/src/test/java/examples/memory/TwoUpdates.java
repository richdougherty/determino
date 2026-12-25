package examples.memory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Message passing whose reader reads by two read-modify-writes, neither of which orders anything by its mode. */
public final class TwoUpdates {
    private TwoUpdates() {}

    private static int x;
    private static int y;
    private static final VarHandle X;
    private static final VarHandle Y;

    static {
        try {
            X = MethodHandles.lookup().findStaticVarHandle(TwoUpdates.class, "x", int.class);
            Y = MethodHandles.lookup().findStaticVarHandle(TwoUpdates.class, "y", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** With {@code writes}, the compare-and-sets expect what the writer writes; else they fail on it. */
    public static String messagePassing(boolean writes) throws InterruptedException {
        x = 0;
        y = 0;
        Thread t = new Thread(() -> {
            x = 1;
            Y.setRelease(1);
        });
        t.start();
        boolean sawY = Y.weakCompareAndSetPlain(writes ? 1 : 0, 2);
        boolean sawX = X.weakCompareAndSetPlain(writes ? 1 : 0, 2);
        t.join();
        return (sawY == writes ? 1 : 0) + " " + (sawX == writes ? 1 : 0);
    }

    /** The second update is a monitor's entry, and a plain load comes after it. */
    public static String thenAMonitor() throws InterruptedException {
        x = 0;
        y = 0;
        Thread t = new Thread(() -> {
            x = 1;
            Y.setRelease(1);
        });
        Object own = new Object();
        t.start();
        boolean sawY = Y.weakCompareAndSetPlain(1, 2);
        int sawX;
        synchronized (own) {
            sawX = x;
        }
        t.join();
        return (sawY ? 1 : 0) + " " + sawX;
    }
}
