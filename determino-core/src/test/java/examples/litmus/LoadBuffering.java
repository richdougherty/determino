package examples.litmus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * Load buffering ({@code r1 = x; y = 1 || r2 = y; x = 1} giving {@code 1 1}) with each thread's load and store ordered,
 * or not, in different ways: fences, release stores, dependencies, and a mix. {@code 1 1} is possible only while some
 * thread's store may go before its load. {@link Litmus} has the plain shapes; {@link ThreeThread} those of three threads.
 *
 * <p>Store no constant but 1 to x and y here: a load may be promised any constant that a loaded class stores to its
 * field, so another makes the search of every program in the class larger. (Those of {@link Coherence} do.)
 */
public final class LoadBuffering {
    private LoadBuffering() {}

    static final class Shared {
        int x;
        int y;
        int z;
        volatile int va;
        volatile int vb;
        int r1 = -1;
        int r2 = -1;
        int r3 = -1;
    }

    private static final VarHandle X;
    private static final VarHandle Y;

    static {
        try {
            X = MethodHandles.lookup().findVarHandle(Shared.class, "x", int.class);
            Y = MethodHandles.lookup().findVarHandle(Shared.class, "y", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static void run(Runnable... threads) throws InterruptedException {
        Thread[] ts = new Thread[threads.length];
        for (int i = 0; i < threads.length; i++) {
            ts[i] = new Thread(threads[i], "T" + (i + 1));
        }
        for (Thread t : ts) {
            t.start();
        }
        for (Thread t : ts) {
            t.join();
        }
    }

    /** A release fence keeps the load before the store after it: forbidden with one on each side. */
    public static String releaseFences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; VarHandle.releaseFence(); s.y = 1; }, () -> { s.r2 = s.y; VarHandle.releaseFence(); s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /** A release store goes after the loads before it. */
    public static String releaseStores() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; Y.setRelease(s, 1); }, () -> { s.r2 = s.y; X.setRelease(s, 1); });
        return s.r1 + " " + s.r2;
    }

    public static String releaseFenceReleaseStore() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; VarHandle.releaseFence(); s.y = 1; }, () -> { s.r2 = s.y; X.setRelease(s, 1); });
        return s.r1 + " " + s.r2;
    }

    /** A release fence on one side, an acquire fence on the other. */
    public static String releaseFenceAcquireFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; VarHandle.releaseFence(); s.y = 1; }, () -> { s.r2 = s.y; VarHandle.acquireFence(); s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /** A data dependency on one side, an acquire fence on the other. */
    public static String dataAcquireFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { int r = s.x; s.r1 = r; s.y = r; }, () -> { s.r2 = s.y; VarHandle.acquireFence(); s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    public static String dataReleaseFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { int r = s.x; s.r1 = r; s.y = r; }, () -> { s.r2 = s.y; VarHandle.releaseFence(); s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    public static String dataReleaseStore() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { int r = s.x; s.r1 = r; s.y = r; }, () -> { s.r2 = s.y; X.setRelease(s, 1); });
        return s.r1 + " " + s.r2;
    }

    /** A fence on one side only: the other's store may still go first. */
    public static String oneAcquireFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; VarHandle.acquireFence(); s.y = 1; }, () -> { s.r2 = s.y; s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    public static String oneReleaseFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; VarHandle.releaseFence(); s.y = 1; }, () -> { s.r2 = s.y; s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    public static String oneReleaseStore() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; Y.setRelease(s, 1); }, () -> { s.r2 = s.y; s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /** The fenced side stores what no constant gives ({@code z + 1}): {@code 1 6}, only by the other side's store going first. */
    public static String oneAcquireFenceComputed() throws InterruptedException {
        Shared s = new Shared();
        s.z = 5;
        run(() -> { s.r1 = s.x; VarHandle.acquireFence(); s.y = s.z + 1; }, () -> { s.r2 = s.y; s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /** A release store doesn't hold a later store behind the loads before it: allowed, though both sides have one. */
    public static String releaseStoreBetween() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.va = 1; s.y = 1; }, () -> { s.r2 = s.y; s.vb = 1; s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /** T1's load handed on to T2 by a volatile, T2's store after that, T3's load and fenced store: a circle if all read 1. */
    public static String volatileThenFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.va = 1; }, () -> { s.r3 = s.va; s.y = 1; },
                () -> { s.r2 = s.y; VarHandle.acquireFence(); s.x = 1; });
        return s.r1 + " " + s.r3 + " " + s.r2;
    }

    /** {@link #volatileThenFence} with a monitor for the hand-over ({@code z}, guarded by it, says which way it went). */
    public static String monitorThenFence() throws InterruptedException {
        Shared s = new Shared();
        Object lock = new Object();
        run(() -> { s.r1 = s.x; synchronized (lock) { s.z = 1; } },
                () -> { synchronized (lock) { s.r3 = s.z; } s.y = 1; },
                () -> { s.r2 = s.y; VarHandle.acquireFence(); s.x = 1; });
        return s.r1 + " " + s.r3 + " " + s.r2;
    }

    /** Only T1's store may go before its load, and what the load then reads is a release store: {@code 1 1}, allowed. */
    public static String fromReleaseStore() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.y = 1; }, () -> { s.r2 = (int) Y.getAcquire(s); X.setRelease(s, 1); });
        return s.r1 + " " + s.r2;
    }
}
