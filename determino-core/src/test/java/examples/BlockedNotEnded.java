package examples;

import java.util.concurrent.CountDownLatch;

/** W waits on a latch that M counts down; W then records that it got through. */
public class BlockedNotEnded {
    static volatile boolean wDone;

    public static String run() throws InterruptedException {
        wDone = false;
        CountDownLatch latch = new CountDownLatch(1);
        boolean[] mSawW = new boolean[1];
        Thread w = new Thread(() -> {
            try {
                latch.await();
            } catch (InterruptedException e) {
                return;
            }
            wDone = true;
        }, "W");
        Thread m = new Thread(() -> {
            latch.countDown();
            mSawW[0] = wDone;
        }, "M");
        w.start();
        m.start();
        w.join();
        m.join();
        return "M saw W done: " + mSawW[0];
    }
}
