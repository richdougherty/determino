package examples.litmus;

import java.lang.invoke.VarHandle;

/**
 * Three-thread litmus tests from herd7's catalogue (3.SB, 3.LB, WWC, W+RWC, Z6.3, 3.2W), with plain accesses and with the
 * fences that forbid their weak outcomes. Which outcomes each model allows is in {@code LitmusTest.herd7ThreeThreads},
 * checked against herd7's verdicts for each program as HotSpot compiles it.
 *
 * <p>Outside {@link Litmus} so that adding to it leaves {@code RewrittenBytesTest}'s digests as they are.
 */
public final class ThreeThread {
    private ThreeThread() {}

    static final class Shared {
        int x;
        int y;
        int z;
        volatile int vx;
        volatile int vy;
        volatile int vz;
        int r1 = -1;
        int r2 = -1;
        int r3 = -1;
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

    /** 3.SB: store buffering around three threads. 0 0 0 needs every store to wait past its thread's load. */
    public static String SB() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.r1 = s.y; }, () -> { s.y = 1; s.r2 = s.z; }, () -> { s.z = 1; s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    public static String SB_fullFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.fullFence(); s.r1 = s.y; },
                () -> { s.y = 1; VarHandle.fullFence(); s.r2 = s.z; },
                () -> { s.z = 1; VarHandle.fullFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    public static String SB_volatile() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.vx = 1; s.r1 = s.vy; }, () -> { s.vy = 1; s.r2 = s.vz; }, () -> { s.vz = 1; s.r3 = s.vx; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** 3.LB: load buffering around three threads. 1 1 1 needs each write to go before its thread's read. */
    public static String LB() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.y = 1; }, () -> { s.r2 = s.y; s.z = 1; }, () -> { s.r3 = s.z; s.x = 1; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** 3.LB with each write the value read: 1 1 1 would be out of thin air. */
    public static String LB_data() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { int r = s.x; s.r1 = r; s.y = r; },
                () -> { int r = s.y; s.r2 = r; s.z = r; },
                () -> { int r = s.z; s.r3 = r; s.x = r; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /**
     * WWC: T2 passes on the 2 it read of x, T3 reads it and writes x = 1, yet x ends 2 (T1's write after T3's in
     * coherence): 2 2 2.
     */
    public static String WWC() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 2, () -> { int r = s.x; s.r1 = r; s.y = r; }, () -> { s.r2 = s.y; s.x = 1; });
        return s.r1 + " " + s.r2 + " " + s.x;
    }

    public static String WWC_releaseFences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 2,
                () -> { int r = s.x; s.r1 = r; VarHandle.releaseFence(); s.y = r; },
                () -> { s.r2 = s.y; VarHandle.releaseFence(); s.x = 1; });
        return s.r1 + " " + s.r2 + " " + s.x;
    }

    /** W+RWC: T2 sees T1's x = 1 but not T3's y = 1, and T3 doesn't see x = 1: 1 0 0. */
    public static String WRWC() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> { s.r1 = s.x; s.r2 = s.y; }, () -> { s.y = 1; s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    public static String WRWC_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1,
                () -> { s.r1 = s.x; VarHandle.fullFence(); s.r2 = s.y; },
                () -> { s.y = 1; VarHandle.fullFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /**
     * Z6.3: T1 writes x then y, T2 overwrites y then writes z, T3 sees z but not x, and y ends 2 (T2's after T1's):
     * 2 1 0.
     */
    public static String Z6_3() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.y = 1; }, () -> { s.y = 2; s.z = 1; }, () -> { s.r1 = s.z; s.r2 = s.x; });
        return s.y + " " + s.r1 + " " + s.r2;
    }

    public static String Z6_3_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.fullFence(); s.y = 1; },
                () -> { s.y = 2; VarHandle.fullFence(); s.z = 1; },
                () -> { s.r1 = s.z; VarHandle.loadLoadFence(); s.r2 = s.x; });
        return s.y + " " + s.r1 + " " + s.r2;
    }

    /**
     * Z6.3 with release fences in the writers and an acquire fence in the reader: lwsync on PPC64, which isn't
     * cumulative through the coherence edge between T1's and T2's writes of y, so POWER allows 2 1 0; ARMv7 (where
     * HotSpot's release fence is a full DMB), AArch64 and x86 forbid it.
     */
    public static String Z6_3_release() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.releaseFence(); s.y = 1; },
                () -> { s.y = 2; VarHandle.releaseFence(); s.z = 1; },
                () -> { s.r1 = s.z; VarHandle.acquireFence(); s.r2 = s.x; });
        return s.y + " " + s.r1 + " " + s.r2;
    }

    /**
     * 3.2W: each thread writes two locations, and each second write is overwritten by the next thread's first: x, y
     * and z all end 2.
     */
    public static String TwoW() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 2; s.y = 1; }, () -> { s.y = 2; s.z = 1; }, () -> { s.z = 2; s.x = 1; });
        return s.x + " " + s.y + " " + s.z;
    }

    public static String TwoW_releaseFences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 2; VarHandle.releaseFence(); s.y = 1; },
                () -> { s.y = 2; VarHandle.releaseFence(); s.z = 1; },
                () -> { s.z = 2; VarHandle.releaseFence(); s.x = 1; });
        return s.x + " " + s.y + " " + s.z;
    }
}
