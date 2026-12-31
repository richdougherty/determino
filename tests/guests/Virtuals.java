import java.util.concurrent.CountDownLatch;

/** Virtual threads that wait in each way, one that never ran, and one that ends. main says what `getState` has. */
public class Virtuals {
    static final Object MONITOR = new Object(), NOTICE = new Object();
    static final CountDownLatch OPENED = new CountDownLatch(1);

    interface Waits {
        void run() throws InterruptedException;
    }

    static void await(Waits how) {
        try {
            how.run();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static Thread start(String name, Waits how) {
        return Thread.ofVirtual().name(name).start(() -> await(how));
    }

    public static void main(String[] args) throws InterruptedException {
        Thread[] all = new Thread[6];
        synchronized (MONITOR) {
            all[0] = start("parks", OPENED::await);
            all[1] = start("sleeps", () -> Thread.sleep(100_000));
            all[2] = start("enters", () -> {
                synchronized (MONITOR) {
                    MONITOR.notify();
                }
            });
            all[3] = start("awaits", () -> {
                synchronized (NOTICE) {
                    NOTICE.wait();
                }
            });
            all[4] = Thread.ofVirtual().name("unstarted").unstarted(() -> {});
            all[5] = start("ends", () -> {});
            Thread.sleep(50);
            for (Thread t : all) {
                System.out.println(t.getName() + " " + t.getState());
            }
            Thread.sleep(50);
        }
    }
}
