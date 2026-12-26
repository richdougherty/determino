import java.util.concurrent.locks.LockSupport;

/**
 * One carrier. The first virtual thread is held up with a monitor, and the second would like to run.
 */
public class Pinned {
    static final Object MONITOR = new Object();

    static void hold(Runnable how) throws InterruptedException {
        System.setProperty("jdk.virtualThreadScheduler.parallelism", "1");
        Thread.startVirtualThread(how);
        Thread.startVirtualThread(() -> System.out.println("the second ran")).join();
    }

    public static void main(String[] args) throws InterruptedException {
        hold(() -> {
            synchronized (MONITOR) {
                LockSupport.park();
            }
        });
    }

    /** It waits: then the pool begins another carrier. */
    static class Waits {
        public static void main(String[] args) throws InterruptedException {
            hold(() -> {
                synchronized (MONITOR) {
                    try {
                        MONITOR.wait();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
            });
        }
    }

    /** It parks without the monitor, and leaves its carrier. */
    static class Free {
        public static void main(String[] args) throws InterruptedException {
            hold(LockSupport::park);
        }
    }
}
