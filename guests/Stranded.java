/**
 * A monitor is let go while a virtual thread waits for it, and after that one a platform thread. The virtual thread is told,
 * but the only carrier is busy until the platform thread has had the monitor: which nobody wakes.
 */
public class Stranded {
    static volatile boolean had;

    static synchronized void enters(boolean says) {
        had |= says;
    }

    static void in(Thread t, Thread.State state) throws InterruptedException {
        while (t.getState() != state) {
            Thread.sleep(1);
        }
        // For a real JVM: before it stands still, it spins for a while.
        Thread.sleep(200);
    }

    public static void main(String[] args) throws InterruptedException {
        System.setProperty("jdk.virtualThreadScheduler.parallelism", "1");
        System.setProperty("jdk.virtualThreadScheduler.maxPoolSize", "1");
        boolean platformFirst = args.length > 0;
        Thread platform = new Thread(() -> enters(true));
        synchronized (Stranded.class) {
            if (platformFirst) {
                platform.start();
                in(platform, Thread.State.BLOCKED);
            }
            in(Thread.startVirtualThread(() -> enters(false)), Thread.State.BLOCKED);
            if (!platformFirst) {
                platform.start();
                in(platform, Thread.State.BLOCKED);
            }
            Thread.startVirtualThread(() -> {
                while (!had) {
                    Thread.onSpinWait();
                }
            });
            Thread.sleep(200);
        }
        platform.join();
        System.out.println("had it");
    }

    static class PlatformFirst {
        public static void main(String[] args) throws InterruptedException {
            Stranded.main(new String[1]);
        }
    }
}
