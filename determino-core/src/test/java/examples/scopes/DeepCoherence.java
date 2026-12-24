package examples.scopes;

/**
 * Coherence order far from the order of execution, deeper than the JMM's default history: T1 writes {@code x} 33
 * times and then a flag; T2 sees the flag, writes {@code x = 34}, and reads {@code x} back as T1's first write.
 * {@code "1 1"} needs T2's write placed before all 33 of T1's in coherence order.
 */
public class DeepCoherence {
    static final int WRITES = 33;

    static final class Shared {
        int x;
        int f;
        int r1;
        int r2;
    }

    public static String run() throws InterruptedException {
        Shared s = new Shared();
        Thread t1 = new Thread(() -> {
            for (int i = 1; i <= WRITES; i++) {
                s.x = i;
            }
            s.f = 1;
        });
        Thread t2 = new Thread(() -> {
            s.r1 = s.f;
            s.x = WRITES + 1;
            s.r2 = s.x;
        });
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        return s.r1 + " " + s.r2;
    }
}
