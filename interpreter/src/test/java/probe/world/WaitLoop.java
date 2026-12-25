package probe.world;

/** The same with the loop the API asks for: right also where a wait may end for no reason. */
public class WaitLoop {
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
            while (!told) {
                lock.wait();
            }
            seen = told;
        }
        teller.join();
        return seen ? "told" : "woke untold";
    }
}
