package examples;

/**
 * Store buffering where the second thread does some work of its own (plain stores to another field) between its
 * store and its load: {@code "r1 r2"}. Under X86_64 0 0 needs the first thread's store still in its buffer when the
 * second loads, many steps after it was made.
 */
public class StoreBufferingAfterWork {
    static int x, y, z;

    public static String run(int work) throws InterruptedException {
        int[] r = new int[2];
        Thread a = new Thread(() -> {
            x = 1;
            r[0] = y;
        }, "T1");
        Thread b = new Thread(() -> {
            y = 1;
            for (int i = 0; i < work; i++) {
                z = i;
            }
            r[1] = x;
        }, "T2");
        a.start();
        b.start();
        a.join();
        b.join();
        return r[0] + " " + r[1];
    }
}
