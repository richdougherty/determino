package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.locks.StampedLock;

/**
 * An optimistic reader of a {@link StampedLock} against a writer that got its write lock by converting a read lock.
 * {@code StampedLock} puts a store-store fence after the compare-and-set that takes the write lock, so that no reader
 * sees a guarded store and still finds the lock as it was; in the JDK (21 here) {@code tryConvertToWriteLock}
 * has it for an optimistic stamp and not for a read lock's.
 */
public final class StampedLockUpgrade {
    private StampedLockUpgrade() {}

    static final class Guarded {
        final StampedLock lock = new StampedLock();
        int left;
        int right;
        String seen = "invalid";
    }

    /** The writer converts a read lock, as it stands in the JDK. */
    public static String fromReadLock() throws InterruptedException {
        return race(0);
    }

    /** With the fence the JDK leaves out. */
    public static String fromReadLockFenced() throws InterruptedException {
        return race(1);
    }

    /** The writer converts an optimistic stamp: fenced in the JDK. */
    public static String fromOptimisticStamp() throws InterruptedException {
        return race(2);
    }

    private static String race(int how) throws InterruptedException {
        Guarded g = new Guarded();
        Thread writer = new Thread(() -> {
            long stamp = g.lock.tryConvertToWriteLock(how == 2 ? g.lock.tryOptimisticRead() : g.lock.readLock());
            if (stamp == 0) {
                throw new AssertionError("not converted");
            }
            if (how == 1) {
                VarHandle.storeStoreFence();
            }
            g.left = 1;
            g.right = 1;
            g.lock.unlockWrite(stamp);
        }, "writer");
        Thread reader = new Thread(() -> {
            long stamp = g.lock.tryOptimisticRead();
            int left = g.left, right = g.right;
            if (stamp != 0 && g.lock.validate(stamp)) {
                g.seen = left + " " + right;
            }
        }, "reader");
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return g.seen;
    }

    /** The same in small: {@code state} is the lock word, {@code data} what it guards. */
    static final class Small {
        int state;
        int data;
        int r1 = -1;
        int r2 = -1;
    }

    private static final VarHandle STATE;

    static {
        try {
            STATE = MethodHandles.lookup().findVarHandle(Small.class, "state", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** {@code 1 0}: the reader has the new data and the old lock word. */
    public static String small() throws InterruptedException {
        return small(false);
    }

    public static String smallFenced() throws InterruptedException {
        return small(true);
    }

    private static String small(boolean fenced) throws InterruptedException {
        Small s = new Small();
        Thread writer = new Thread(() -> {
            STATE.compareAndSet(s, 0, 1);
            if (fenced) {
                VarHandle.storeStoreFence();
            }
            s.data = 1;
        }, "writer");
        Thread reader = new Thread(() -> {
            s.r1 = s.data;
            VarHandle.acquireFence();
            s.r2 = (int) STATE.getVolatile(s);
        }, "reader");
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return s.r1 + " " + s.r2;
    }
}
