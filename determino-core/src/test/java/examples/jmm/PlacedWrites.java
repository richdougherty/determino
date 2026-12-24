package examples.jmm;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/**
 * Two threads write one location without synchronising with each other; after both are joined, main reads it and
 * updates it atomically. Whichever write is last in the location's coherence order, main is then alone: its read and
 * its read-modify-write see the same value, so the compare-and-set succeeds and the increment adds one.
 */
public class PlacedWrites {
    volatile int field;
    static final AtomicIntegerFieldUpdater<PlacedWrites> FIELD = AtomicIntegerFieldUpdater.newUpdater(PlacedWrites.class, "field");
    int plain;

    /** {@code lazySet}s of 1 and 2, then {@code compareAndSet(get(), 9)}: the value read, and whether the CAS held. */
    public static String casAfterLazySets() throws InterruptedException {
        AtomicInteger a = new AtomicInteger();
        join(() -> a.lazySet(1), () -> a.lazySet(2));
        int v = a.get();
        return v + " " + a.compareAndSet(v, 9);
    }

    /** {@code lazySet}s of 1 and 2, then {@code getAndIncrement}: the value read, and the value after. */
    public static String incrementAfterLazySets() throws InterruptedException {
        AtomicInteger a = new AtomicInteger();
        join(() -> a.lazySet(1), () -> a.lazySet(2));
        int v = a.get();
        int before = a.getAndIncrement();
        return v + " " + before + " " + a.get();
    }

    /** Plain writes of 1 and 2 to a field, then a field updater's {@code compareAndSet(read, 9)}. */
    public static String updaterCasAfterPlainWrites() throws InterruptedException {
        PlacedWrites p = new PlacedWrites();
        join(() -> FIELD.lazySet(p, 1), () -> FIELD.lazySet(p, 2));
        int v = FIELD.get(p);
        return v + " " + FIELD.compareAndSet(p, v, 9);
    }

    private static void join(Runnable a, Runnable b) throws InterruptedException {
        Thread t1 = new Thread(a), t2 = new Thread(b);
        t1.start();
        t2.start();
        t1.join();
        t2.join();
    }
}
