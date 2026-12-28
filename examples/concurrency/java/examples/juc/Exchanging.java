package examples.juc;

import java.util.concurrent.Exchanger;

/** Two threads swap buffers through an {@code Exchanger}: each must get the other's. */
public final class Exchanging {
    public enum Bug {
        NONE,
        /** Three threads on one exchanger: one is left waiting with no partner. */
        THIRD_PARTY
    }

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        Exchanger<String> ex = new Exchanger<>();
        int n = b == Bug.THIRD_PARTY ? 3 : 2;
        String[] got = new String[n];
        Thread[] threads = new Thread[n];
        for (int i = 0; i < n; i++) {
            int me = i;
            threads[i] = new Thread(() -> {
                try {
                    got[me] = ex.exchange("from" + me);
                } catch (InterruptedException e) {
                    got[me] = "interrupted";
                }
            }, "t" + i);
            threads[i].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return String.join(" ", got);
    }
}
