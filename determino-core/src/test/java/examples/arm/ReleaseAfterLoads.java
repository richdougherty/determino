package examples.arm;

/**
 * A volatile store after a plain load it doesn't depend on: T1 reads x (1, T2's) then stores v, a constant; T3 reads v
 * then x: {@code "r a b"}. On AArch64 an STLR is ordered after every earlier load of its thread, so {@code "1 1 0"} is
 * forbidden under ARM (the JMM allows it: nothing orders T2's write before T3's read).
 */
public class ReleaseAfterLoads {
    static int x;
    static volatile int v;

    public static String run() throws InterruptedException {
        int[] r = new int[3];
        Thread t1 = new Thread(() -> {
            int seen = x;
            v = 1;
            r[0] = seen; // After the volatile store: the store of v has no source.
        }, "T1");
        Thread t2 = new Thread(() -> x = 1, "T2");
        Thread t3 = new Thread(() -> {
            r[1] = v;
            r[2] = x;
        }, "T3");
        t1.start();
        t2.start();
        t3.start();
        t1.join();
        t2.join();
        t3.join();
        return r[0] + " " + r[1] + " " + r[2];
    }
}
