package examples.juc;

import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Phaser;

/**
 * Workers in lock-step rounds: each writes its slot, waits at a barrier, then reads its
 * neighbour's slot from the same round. With {@code CyclicBarrier} or {@code Phaser}.
 */
public final class Barriers {
    public enum Bug {
        NONE,
        NONE_PHASER,
        /** Reads the neighbour before arriving: sees last round's value. */
        READ_BEFORE_AWAIT,
        /** A barrier for one party too many: everyone waits forever. */
        WRONG_PARTIES,
        /** Phaser: {@code arrive} instead of {@code arriveAndAwaitAdvance}, so nobody ever waits. */
        ARRIVE_WITHOUT_WAITING
    }

    private static final int WORKERS = 2;
    private static final int ROUNDS = 2;

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        int[] slots = new int[WORKERS];
        boolean[] ok = new boolean[WORKERS];
        CyclicBarrier barrier = new CyclicBarrier(b == Bug.WRONG_PARTIES ? WORKERS + 1 : WORKERS);
        Phaser phaser = new Phaser(WORKERS);
        boolean usePhaser = b == Bug.NONE_PHASER || b == Bug.ARRIVE_WITHOUT_WAITING;
        Thread[] threads = new Thread[WORKERS];
        for (int w = 0; w < WORKERS; w++) {
            int me = w;
            threads[w] = new Thread(() -> {
                boolean good = true;
                try {
                    for (int round = 1; round <= ROUNDS; round++) {
                        slots[me] = round;
                        int seen = -1;
                        if (b == Bug.READ_BEFORE_AWAIT) {
                            seen = slots[(me + 1) % WORKERS];
                        }
                        if (usePhaser) {
                            if (b == Bug.ARRIVE_WITHOUT_WAITING) {
                                phaser.arrive();
                            } else {
                                phaser.arriveAndAwaitAdvance();
                            }
                        } else {
                            barrier.await();
                        }
                        if (b != Bug.READ_BEFORE_AWAIT) {
                            seen = slots[(me + 1) % WORKERS];
                        }
                        // The neighbour may have moved on to the next round already, but never be behind.
                        good &= seen >= round;
                        // Wait again so nobody overwrites a slot that is still being read.
                        if (usePhaser) {
                            if (b == Bug.ARRIVE_WITHOUT_WAITING) {
                                phaser.arrive();
                            } else {
                                phaser.arriveAndAwaitAdvance();
                            }
                        } else {
                            barrier.await();
                        }
                    }
                } catch (InterruptedException | BrokenBarrierException e) {
                    good = false;
                }
                ok[me] = good;
            }, "w" + w);
            threads[w].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        for (boolean g : ok) {
            if (!g) {
                return "stale";
            }
        }
        return "ok";
    }
}
