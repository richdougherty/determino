package probe.world;

import java.util.concurrent.locks.LockSupport;

/** park() with no loop round it: right unless a park may return for no reason. */
public class ParkOnce {
    static volatile boolean told;

    public static Object run() throws InterruptedException {
        Thread main = Thread.currentThread();
        Thread teller = new Thread(() -> {
            told = true;
            LockSupport.unpark(main);
        });
        teller.start();
        LockSupport.park();
        boolean seen = told;
        teller.join();
        return seen ? "told" : "woke untold";
    }
}
