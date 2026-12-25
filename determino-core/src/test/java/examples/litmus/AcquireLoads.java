package examples.litmus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * An acquire load followed by a plain store, in the middle of a chain: is the store ordered after what the load saw,
 * for a third thread? An acquire load orders what its own thread does after it, and nothing more: the JMM gives the
 * plain store no edge to a reader of it, and HotSpot on PPC64 compiles a load-acquire as {@code lwz; twi; isync}
 * (control and isync, {@code cpu/ppc/ppc.ad} {@code loadI_ac}), which isn't cumulative: herd7 allows WRC and WWC
 * here on POWER. A release (an {@code lwsync}) anywhere on the chain forbids them again: ISA2, WWC_acquireRelease, and
 * {@code acquireFence} (an {@code lwsync} itself). ARMv7, AArch64 and x86 forbid them all.
 */
public final class AcquireLoads {
    private AcquireLoads() {}

    static final class Shared {
        int x;
        int y;
        int z;
        volatile int v;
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

    /** WRC: T2 acquires T1's x, then writes y plainly; T3 acquires y and misses x: 1 1 0, allowed on POWER. */
    public static String WRC_acquirePlain() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1,
                () -> { s.r1 = (int) X.getAcquire(s); s.y = 1; },
                () -> { s.r2 = (int) Y.getAcquire(s); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** ISA2: T1 releases y after x; T2 acquires y, then writes z plainly; T3 acquires z and misses x: 1 1 0. */
    public static String ISA2_acquirePlain() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.setRelease(s, 1); },
                () -> { s.r1 = (int) Y.getAcquire(s); s.z = 1; },
                () -> { s.r2 = (int) Z.getAcquire(s); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** ISA2 with y a volatile field, whose load is a field's and no handle's: 1 1 0. */
    public static String ISA2_volatileField() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.v = 1; },
                () -> { s.r1 = s.v; s.z = 1; },
                () -> { s.r2 = (int) Z.getAcquire(s); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** WRC with volatile reads and plain writes: PPC64's sync comes before the load, its isync after: 1 1 0 too. */
    public static String WRC_volatilePlain() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1,
                () -> { s.r1 = (int) X.getVolatile(s); s.y = 1; },
                () -> { s.r2 = (int) Y.getVolatile(s); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** WRC with acquireFence after plain reads: an lwsync on PPC64, cumulative: 1 1 0 forbidden. */
    public static String WRC_acquireFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1,
                () -> { s.r1 = s.x; VarHandle.acquireFence(); s.y = 1; },
                () -> { s.r2 = s.y; VarHandle.acquireFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /**
     * WWC: T2 acquires T1's x = 1 and writes y; T3 acquires y and writes x = 2, which ends coherence-before x = 1:
     * "1 1 1" (r1, r2, x at the end). Allowed on POWER with isync.
     */
    public static String WWC_acquire() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1,
                () -> { s.r1 = (int) X.getAcquire(s); s.y = 1; },
                () -> { s.r2 = (int) Y.getAcquire(s); s.x = 2; });
        return s.r1 + " " + s.r2 + " " + s.x;
    }

    /** WWC with T2's write a release: its lwsync carries x = 1 on: "1 1 1" forbidden. */
    public static String WWC_acquireRelease() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1,
                () -> { s.r1 = (int) X.getAcquire(s); Y.setRelease(s, 1); },
                () -> { s.r2 = (int) Y.getAcquire(s); s.x = 2; });
        return s.r1 + " " + s.r2 + " " + s.x;
    }

    /**
     * WRC with a volatile read-modify-write in the middle: T2's getAndAdd(x, 0) is {@code sync; lwarx; stwcx.; isync}
     * on PPC64, then its plain store to y. The isync isn't cumulative: 1 1 0 allowed on POWER (herd7:
     * WRC+sync-rmw-isync Sometimes; with lwsync after it, Never).
     */
    public static String WRC_volatileRmw() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1,
                () -> { s.r1 = (int) X.getAndAdd(s, 0); s.y = 1; },
                () -> { s.r2 = (int) Y.getAcquire(s); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }
}
