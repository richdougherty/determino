package examples.litmus;

import java.lang.invoke.VarHandle;

/**
 * Reads through a reference just loaded ({@code b = s.p; b.f}): an address dependency, which POWER, ARMv7 and AArch64
 * keep in order though the JMM's letter doesn't ask them to. With a release fence before the writer's publishing
 * store the dependent read can't see the box's state from before it was filled in; with a plain writer the stores
 * may swap, and it can. Which outcomes each model allows is in {@code LitmusTest.herd7Dependencies}, checked against
 * herd7's verdicts for each program as HotSpot compiles it (a load then a load whose address depends on
 * it). {@link Litmus} has the release-store versions
 * ({@code MP_releaseDependency}, {@code WRC_releaseDependency}) and {@code MP_plainDependency}.
 *
 * <p>Outside {@link Litmus} so that adding to it leaves {@code RewrittenBytesTest}'s digests as they are.
 */
public final class Dependency {
    private Dependency() {}

    static final class Box {
        int f;
    }

    static final class Shared {
        Box p;
        Box q;
        int r1 = -1;
        int r2 = -1;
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

    /** MP, published after a release fence, read through the reference: 1 0 is forbidden everywhere. */
    public static String MP_fence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { Box b = new Box(); b.f = 1; VarHandle.releaseFence(); s.p = b; },
                () -> { Box b = s.p; s.r1 = b == null ? 0 : 1; s.r2 = b == null ? -1 : b.f; });
        return s.r1 + " " + s.r2;
    }

    /**
     * WRC: T2 passes the reference on (a store of what it loaded, a data dependency), T3 reads through it. With a plain
     * writer its two stores may swap, so 1 0 is allowed on POWER, ARMv7 and AArch64; not on x86.
     */
    public static String WRC_plain() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { Box b = new Box(); b.f = 1; s.p = b; },
                () -> s.q = s.p,
                () -> { Box b = s.q; s.r1 = b == null ? 0 : 1; s.r2 = b == null ? -1 : b.f; });
        return s.r1 + " " + s.r2;
    }

    /** WRC as {@link #WRC_plain}, the writer's stores kept in order by a release fence: 1 0 is forbidden everywhere. */
    public static String WRC_fence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { Box b = new Box(); b.f = 1; VarHandle.releaseFence(); s.p = b; },
                () -> s.q = s.p,
                () -> { Box b = s.q; s.r1 = b == null ? 0 : 1; s.r2 = b == null ? -1 : b.f; });
        return s.r1 + " " + s.r2;
    }
}
