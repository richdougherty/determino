package examples.memory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The litmus test R with release stores and an acquire load, on fields, on atomics and on an array's elements: the same
 * instructions, so the same outcomes.
 */
public class ReleaseOrder {
    int x;
    int y;

    private static final VarHandle X;
    private static final VarHandle Y;
    private static final VarHandle ELEMENT = MethodHandles.arrayElementVarHandle(int[].class);

    static {
        try {
            X = MethodHandles.lookup().findVarHandle(ReleaseOrder.class, "x", int.class);
            Y = MethodHandles.lookup().findVarHandle(ReleaseOrder.class, "y", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static void run(Runnable first, Runnable second) throws InterruptedException {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        a.join();
        b.join();
    }

    public static String fields() throws InterruptedException {
        ReleaseOrder s = new ReleaseOrder();
        int[] seen = new int[1];
        run(
                () -> {
                    X.setRelease(s, 1);
                    Y.setRelease(s, 1);
                },
                () -> {
                    Y.setRelease(s, 2);
                    seen[0] = (int) X.getAcquire(s);
                });
        return s.y + " " + seen[0];
    }

    public static String atomics() throws InterruptedException {
        AtomicInteger x = new AtomicInteger();
        AtomicInteger y = new AtomicInteger();
        int[] seen = new int[1];
        run(
                () -> {
                    x.setRelease(1);
                    y.setRelease(1);
                },
                () -> {
                    y.setRelease(2);
                    seen[0] = x.getAcquire();
                });
        return y.get() + " " + seen[0];
    }

    public static String elements() throws InterruptedException {
        int[] a = new int[2];
        int[] seen = new int[1];
        run(
                () -> {
                    ELEMENT.setRelease(a, 0, 1);
                    ELEMENT.setRelease(a, 1, 1);
                },
                () -> {
                    ELEMENT.setRelease(a, 1, 2);
                    seen[0] = (int) ELEMENT.getAcquire(a, 0);
                });
        return a[1] + " " + seen[0];
    }
}
