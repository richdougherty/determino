package probe;

import java.util.concurrent.locks.LockSupport;

/**
 * A hand-over by a volatile field and park: found stuck by a random run when the AArch64 table let an acquire load
 * read its own thread's release store before that store was in memory. Must never be stuck.
 */
public class PingPong {
    static volatile int turn;

    public static Object run() throws Exception {
        Thread main = Thread.currentThread();
        int[] pings = new int[1];
        Thread ponger = new Thread(() -> {
            while (turn != 1) {
                LockSupport.park();
            }
            pings[0]++;
            turn = 0;
            LockSupport.unpark(main);
        });
        ponger.start();
        turn = 1;
        LockSupport.unpark(ponger);
        while (turn != 0) {
            LockSupport.park();
        }
        ponger.join();
        return "" + pings[0];
    }
}
