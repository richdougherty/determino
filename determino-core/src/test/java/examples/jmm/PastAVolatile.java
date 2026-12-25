package examples.jmm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** A plain access that goes past a volatile one of its thread in the direction Java allows: a read after it, a write before it. */
public final class PastAVolatile {
    private int x, y;
    private static final VarHandle X, Y;

    static {
        try {
            X = MethodHandles.lookup().findVarHandle(PastAVolatile.class, "x", int.class);
            Y = MethodHandles.lookup().findVarHandle(PastAVolatile.class, "y", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static void both(Runnable a, Runnable b) throws InterruptedException {
        Thread s = new Thread(a);
        Thread t = new Thread(b);
        s.start();
        t.start();
        s.join();
        t.join();
    }

    /** {@code 1 0}: the plain read of y is made after the volatile read of x that follows it. */
    public static String readAfterAVolatileRead() throws InterruptedException {
        PastAVolatile s = new PastAVolatile();
        int[] r = new int[2];
        both(
                () -> {
                    X.setVolatile(s, 1);
                    Y.setRelease(s, 1);
                },
                () -> {
                    r[0] = s.y;
                    r[1] = (int) X.getVolatile(s);
                });
        return r[0] + " " + r[1];
    }

    /** {@code 2 2 1}: the plain write of y is seen before the volatile write of x that it follows. */
    public static String writeBeforeAVolatileWrite() throws InterruptedException {
        PastAVolatile s = new PastAVolatile();
        int[] r = new int[1];
        both(
                () -> {
                    r[0] = (int) Y.getAndSetRelease(s, 1);
                    X.setVolatile(s, 1);
                },
                () -> {
                    X.setVolatile(s, 2);
                    s.y = 2;
                });
        return r[0] + " " + s.x + " " + s.y;
    }
}
