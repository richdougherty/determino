package probe.world;

/** The classic fault: wait() under an if, not a loop. Right unless a wait may end for no reason. */
public class WaitOnce {
    static final Object lock = new Object();
    static boolean told;

    public static Object run() throws InterruptedException {
        Thread teller = new Thread(() -> {
            synchronized (lock) {
                told = true;
                lock.notifyAll();
            }
        });
        boolean seen;
        synchronized (lock) {
            teller.start();
            if (!told) {
                lock.wait();
            }
            seen = told;
        }
        teller.join();
        return seen ? "told" : "woke untold";
    }
}
