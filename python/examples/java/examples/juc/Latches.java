package examples.juc;

import java.util.concurrent.CountDownLatch;

/** Workers write results and count down a latch; the coordinator awaits it and reads the results. */
public final class Latches {
    public enum Bug {
        NONE,
        /** A worker counts down before writing its result: the coordinator can read it too early. */
        COUNT_DOWN_FIRST
    }

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        int[] results = new int[3];
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(results.length);
        for (int i = 0; i < results.length; i++) {
            int n = i;
            new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    return;
                }
                if (b == Bug.COUNT_DOWN_FIRST) {
                    done.countDown();
                    results[n] = n + 1;
                } else {
                    results[n] = n + 1;
                    done.countDown();
                }
            }, "w" + i).start();
        }
        start.countDown();
        done.await();
        return results[0] + " " + results[1] + " " + results[2];
    }
}
