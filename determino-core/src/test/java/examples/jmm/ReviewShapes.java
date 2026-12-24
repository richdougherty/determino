package examples.jmm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Shapes from the review of the Java memory model. */
public final class ReviewShapes {
    private int a;
    private volatile int v;
    private int x;
    private static final VarHandle X;

    static {
        try {
            X = MethodHandles.lookup().findVarHandle(ReviewShapes.class, "x", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static void all(Thread... ts) throws InterruptedException {
        for (Thread t : ts) {
            t.start();
        }
        for (Thread t : ts) {
            t.join();
        }
    }

    public static String overwrittenVolatile() throws Exception {
        ReviewShapes s = new ReviewShapes();
        int[] r = new int[2];
        all(
                new Thread(() -> {
                    s.a = 1;
                    s.v = 1;
                }),
                new Thread(() -> s.v = 2),
                new Thread(() -> {
                    r[0] = s.v;
                    r[1] = s.a;
                }));
        return r[0] + " " + r[1] + " " + s.v;
    }

    public static String opaqueAfterPlain() throws Exception {
        ReviewShapes s = new ReviewShapes();
        int[] r = new int[3];
        all(
                new Thread(() -> {
                    s.x = 1;
                    s.x = 2;
                    s.x = 3;
                }),
                new Thread(() -> {
                    r[0] = (int) X.getOpaque(s);
                    r[1] = s.x;
                    r[2] = (int) X.getOpaque(s);
                }));
        return r[0] + " " + r[1] + " " + r[2];
    }

    public static String readBeforeWriteCoherence() throws Exception {
        ReviewShapes s = new ReviewShapes();
        int[] r = new int[2];
        all(
                new Thread(() -> s.x = 2),
                new Thread(() -> {
                    r[0] = s.x;
                    s.v = 1;
                }),
                new Thread(() -> {
                    r[1] = s.v;
                    s.x = 1;
                }));
        return r[0] + " " + r[1] + " " + s.x;
    }
}
