package examples.arm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * Two stores with a monitor's entry between them, read the other way round by a second thread: {@code "seen first"}.
 * The entry's load acquires (an LDAXR or CASA), and AArch64 keeps it after its thread's earlier STLRs, so when the first store
 * is a volatile one, or a monitor is let go after it, {@code "2 0"} is forbidden. After a plain store alone it is allowed, and
 * after a {@code setRelease}, which HotSpot makes of a barrier and a plain store.
 */
public class LockAfterRelease {
    static final VarHandle FIRST;

    static {
        try {
            FIRST = MethodHandles.lookup().findStaticVarHandle(LockAfterRelease.class, "first", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static int first;
    static int second;
    static final Object LOCK = new Object();
    static final Object OTHER = new Object();

    public static String volatileStore() throws InterruptedException {
        return outcome(() -> {
            FIRST.setVolatile(1);
            synchronized (LOCK) {
                second = 2;
            }
        });
    }

    public static String releaseStore() throws InterruptedException {
        return outcome(() -> {
            FIRST.setRelease(1);
            synchronized (LOCK) {
                second = 2;
            }
        });
    }

    public static String otherLock() throws InterruptedException {
        return outcome(() -> {
            synchronized (OTHER) {
                first = 1;
            }
            synchronized (LOCK) {
                second = 2;
            }
        });
    }

    public static String plainStore() throws InterruptedException {
        return outcome(() -> {
            first = 1;
            synchronized (LOCK) {
                second = 2;
            }
        });
    }

    private static String outcome(Runnable writes) throws InterruptedException {
        int[] r = new int[2];
        Thread writer = new Thread(writes, "writer");
        Thread reader = new Thread(() -> {
            r[0] = second;
            VarHandle.fullFence();
            r[1] = first;
        }, "reader");
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return r[0] + " " + r[1];
    }
}
