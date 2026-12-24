package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** A thread adds to a counter many times, then stores a constant, which another thread's read may take before it is written. */
public final class ManyBeforeAPromise {
    private static final VarHandle Y;

    static {
        try {
            Y = MethodHandles.lookup().findStaticVarHandle(ManyBeforeAPromise.class, "y", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static int y;

    private ManyBeforeAPromise() {}

    public static String adds(int times) throws InterruptedException {
        int[] read = new int[1];
        Thread reader = new Thread(() -> read[0] = y);
        Thread writer = new Thread(() -> {
            for (int i = 0; i < times; i++) {
                Y.getAndAdd(1);
            }
            y = 5000;
        });
        reader.start();
        writer.start();
        reader.join();
        writer.join();
        return read[0] + " " + y;
    }
}
