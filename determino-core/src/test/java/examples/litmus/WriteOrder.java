package examples.litmus;

/**
 * Two threads write to different locations, and a third sees which write came first in memory's order: after an
 * acquiring read of {@code z}, a plain read of {@code x} may still return 0 only if {@code x = 1} is later in
 * that order than {@code z = 1}. Usually T2 runs first and it isn't. On ARM, where memory is one order, the two
 * writes don't commute though they touch different things.
 */
public final class WriteOrder {
    private WriteOrder() {}

    static final class Shared {
        int x;
        int f;
        int y;
        volatile int z;
        int a = -1;
        int c = -1;
    }

    public static String race() throws InterruptedException {
        Shared s = new Shared();
        Thread t2 = new Thread(() -> { s.x = 1; s.f = 1; }, "T2");
        Thread t1 = new Thread(() -> { s.y = 1; s.z = 1; }, "T1");
        Thread t4 = new Thread(() -> {
            while (s.f != 1) {
                Thread.onSpinWait();
            }
            s.a = s.z;
            s.c = s.x;
        }, "T4");
        t2.start();
        t1.start();
        t4.start();
        t2.join();
        t1.join();
        t4.join();
        return s.a + " " + s.c;
    }
}
