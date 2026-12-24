package examples.arm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Load buffering, {@code r0 = x; y = 1 || r1 = y; x = 1}, with three kinds of store ({@code ArmEarlyReadsTest}). */
public class EarlyReads {
    static final class S {
        int x, y, r0, r1;
    }

    static final VarHandle X, Y;

    static {
        try {
            X = MethodHandles.lookup().findVarHandle(S.class, "x", int.class);
            Y = MethodHandles.lookup().findVarHandle(S.class, "y", int.class);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static String both(S s, Runnable one, Runnable two) throws InterruptedException {
        Thread a = new Thread(one), b = new Thread(two);
        a.start();
        b.start();
        a.join();
        b.join();
        return s.r0 + " " + s.r1;
    }

    public static String plain() throws InterruptedException {
        S s = new S();
        return both(
                s,
                () -> {
                    s.r0 = (int) X.getAcquire(s);
                    s.y = 1;
                },
                () -> {
                    s.r1 = s.y;
                    s.x = 1;
                });
    }

    public static String release() throws InterruptedException {
        S s = new S();
        return both(
                s,
                () -> {
                    s.r0 = (int) X.getAcquire(s);
                    Y.setRelease(s, 1);
                },
                () -> {
                    s.r1 = s.y;
                    s.x = 1;
                });
    }

    public static String opaque() throws InterruptedException {
        S s = new S();
        return both(
                s,
                () -> {
                    s.r0 = (int) X.getOpaque(s);
                    Y.setOpaque(s, 1);
                },
                () -> {
                    s.r1 = (int) Y.getOpaque(s);
                    X.setOpaque(s, 1);
                });
    }
}
