package examples.litmus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * Coherence: each location's writes have one order, which no thread sees run backwards, and which threads' fences may
 * tie to other locations' (2+2W). Shapes the generated tests ({@code GeneratedLitmusTest}) found models get wrong.
 */
public final class Coherence {
    private Coherence() {}

    static final class Shared {
        int x;
        int y;
        int z;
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

    /** One location, read twice by T1, plainly and then as a volatile: never backwards ({@code 1 0}). */
    public static String readThenVolatileRead() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.r2 = (int) X.getVolatile(s); }, () -> s.x = 1);
        return s.r1 + " " + s.r2;
    }

    /** {@link #readThenVolatileRead} with a read-modify-write for the second read. */
    public static String readThenGetAndAdd() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.r2 = (int) X.getAndAddRelease(s, 5); }, () -> s.x = 1);
        return s.r1 + " " + s.r2;
    }

    /**
     * Message passing whose reader reads the flag plainly and then acquires it: {@code 1 0} (r2 the acquiring read, r3
     * the data) is forbidden, though the first read may go before the flag's store.
     */
    public static String readThenAcquire() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.r2 = (int) X.getAcquire(s); s.r3 = s.z; }, () -> { s.z = 1; VarHandle.releaseFence(); s.x = 1; });
        return s.r2 + " " + s.r3;
    }

    /** T1 reads T2's 2 and then writes 1 to the same location, which so ends 1, not 2 ({@code 2 2}): a write goes after what its thread read. */
    public static String readThenOverwrite() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.y = 1; s.x = 1; }, () -> { s.r2 = s.y; s.x = 2; });
        return s.r1 + " " + s.x;
    }

    /**
     * T1's two stores to y, the first depending on its read: a compiler that schedules the load late keeps the first
     * store after it, and the second after the first. T1 reading 1 ({@code 1 1}) leaves y at 2.
     */
    public static String storesAfterLateLoad() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { int r = s.x; s.r1 = r; if (r == 1) { s.y = 1; } s.y = 2; }, () -> { s.r2 = s.y; s.x = 1; });
        return s.r1 + " " + s.y;
    }

    /** T1 reads x twice through one reference, with another load between: never backwards ({@code 1 0}). */
    public static String readTwice() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.r3 = s.y; s.r2 = s.x; }, () -> { s.x = 1; s.y = 1; });
        return s.r1 + " " + s.r2;
    }

    /** T1 reads x plainly, then with a compare-and-exchange that fails: never backwards ({@code 1 0}). */
    public static String readThenFailedExchange() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.r2 = (int) X.compareAndExchangeRelease(s, 5, 6); }, () -> s.x = 1);
        return s.r1 + " " + s.r2;
    }

    /** The other way round, though the exchange acquires nothing: never {@code 1 0}. */
    public static String failedExchangeThenRead() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = (int) X.compareAndExchangeRelease(s, 0, 2); s.r2 = s.x; }, () -> { s.y = 1; s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /**
     * 2+2W with a fence between each thread's stores: {@code 2 1} would put T2's x after T1's and T1's y after T2's,
     * though each thread's fence sends its first store out before its second.
     */
    public static String twoPlusTwoWFenced() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.y = 1; VarHandle.storeStoreFence(); s.x = 1; }, () -> { s.x = 2; VarHandle.releaseFence(); s.y = 2; });
        return s.x + " " + s.y;
    }

    /** {@link #twoPlusTwoWFenced} with a third thread that reads x. */
    public static String twoPlusTwoWFencedRead() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; }, () -> { s.y = 1; VarHandle.storeStoreFence(); s.x = 1; },
                () -> { s.x = 2; VarHandle.releaseFence(); s.y = 2; });
        return s.r1 + " " + s.x + " " + s.y;
    }

    /**
     * T2's x = 2 goes out after its y = 2: T1 reads 2 from y, and its later swap of x still returns 0 ({@code 2 0}).
     * JMM and ARM allow it.
     */
    public static String swapBeforeAnEarlierStore() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.y; VarHandle.acquireFence(); s.r2 = (int) X.compareAndExchange(s, 0, 1); }, () -> { s.x = 2; s.y = 2; });
        return s.r1 + " " + s.r2;
    }

    /** {@link #swapBeforeAnEarlierStore} with an acquiring read of y, which isn't satisfied ahead of time. */
    public static String acquireThenSwapBeforeAnEarlierStore() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = (int) Y.getAcquire(s); s.r2 = (int) X.compareAndExchange(s, 0, 1); }, () -> { s.x = 2; s.y = 2; });
        return s.r1 + " " + s.r2;
    }
}
