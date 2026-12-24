package examples.litmus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * Release and acquire across herd7's shapes (ISA2, WRC, RWC, S, R, LB, MP), and 3.2W: what a chain of release
 * stores and acquire loads orders, and what it doesn't. Which outcomes each model allows is in
 * {@code LitmusTest.herd7ReleaseAcquire}, checked against herd7's verdicts for each program as HotSpot compiles
 * it.
 *
 * <p>Release/acquire is causal, not sequentially consistent: R and RWC need a store then a load of another location
 * to stay in order, which only AArch64 gives them (HotSpot's {@code STLR} then {@code LDAR}, which are RCsc). POWER
 * ({@code lwsync}), ARMv7 ({@code DMB}) and x86 let the load go first.
 *
 * <p>Outside {@link Litmus} so that adding to it leaves {@code RewrittenBytesTest}'s digests as they are.
 */
public final class ReleaseAcquire {
    private ReleaseAcquire() {}

    static final class Shared {
        int x;
        int y;
        int z;
        int r1 = -1;
        int r2 = -1;
        int r3 = -1;
    }

    static final VarHandle X;
    static final VarHandle Y;
    static final VarHandle Z;

    static {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            X = l.findVarHandle(Shared.class, "x", int.class);
            Y = l.findVarHandle(Shared.class, "y", int.class);
            Z = l.findVarHandle(Shared.class, "z", int.class);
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

    /** ISA2: x passed on through two release/acquire pairs. 1 1 0 would break the chain: forbidden everywhere. */
    public static String ISA2() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.setRelease(s, 1); },
                () -> { s.r1 = (int) Y.getAcquire(s); Z.setRelease(s, 1); },
                () -> { s.r2 = (int) Z.getAcquire(s); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** WRC: T2 sees T1's x, then releases y; T3 acquires y and must see x (release is cumulative): 1 1 0 forbidden. */
    public static String WRC() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1,
                () -> { s.r1 = (int) X.getAcquire(s); Y.setRelease(s, 1); },
                () -> { s.r2 = (int) Y.getAcquire(s); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /**
     * RWC: T2 sees x but not y, and T3 writes y then doesn't see x: 1 0 0. T3's release store then acquire load may
     * swap except on AArch64.
     */
    public static String RWC() throws InterruptedException {
        Shared s = new Shared();
        run(() -> X.setRelease(s, 1),
                () -> { s.r1 = (int) X.getAcquire(s); s.r2 = (int) Y.getAcquire(s); },
                () -> { Y.setRelease(s, 1); s.r3 = (int) X.getAcquire(s); });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** S: T2 acquires T1's y, then writes x = 1, yet x ends 2 (T1's write after it): 2 1, forbidden. */
    public static String S() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 2; Y.setRelease(s, 1); }, () -> { s.r1 = (int) Y.getAcquire(s); s.x = 1; });
        return s.x + " " + s.r1;
    }

    /**
     * R: T2's release y = 2 lands after T1's y = 1, yet its acquire load of x misses T1's x = 1: 2 0. Allowed but on
     * AArch64.
     */
    public static String R() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.setRelease(s, 1); }, () -> { Y.setRelease(s, 2); s.r1 = (int) X.getAcquire(s); });
        return s.y + " " + s.r1;
    }

    /** LB with release stores: a release store keeps the load before it ahead, so 1 1 is forbidden. */
    public static String LB_release() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; Y.setRelease(s, 1); }, () -> { s.r2 = s.y; X.setRelease(s, 1); });
        return s.r1 + " " + s.r2;
    }

    /** LB with acquire loads: an acquire load keeps the store after it behind, so 1 1 is forbidden. */
    public static String LB_acquire() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = (int) X.getAcquire(s); s.y = 1; }, () -> { s.r2 = (int) Y.getAcquire(s); s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    public static String LB_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; VarHandle.fullFence(); s.y = 1; },
                () -> { s.r2 = s.y; VarHandle.fullFence(); s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /** MP with an acquire fence in the reader only: the writer's stores may still swap, so 1 0 is allowed (not on x86). */
    public static String MP_acquireFenceOnly() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.y = 1; }, () -> { s.r1 = s.y; VarHandle.acquireFence(); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }
}
