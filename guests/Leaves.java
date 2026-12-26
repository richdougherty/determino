/** A virtual thread waits for a monitor, or on it, and main lets it go on: a test interrupts the one with the other. */
public class Leaves {
    static final Object MONITOR = new Object();
    static volatile int in;
    static volatile int goes;
    static boolean told;

    static void waits(long time) throws InterruptedException {
        Thread v = Thread.startVirtualThread(() -> {
            in = 1;
            synchronized (MONITOR) {
                while (!told) {
                    try {
                        MONITOR.wait(time);
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
            }
            System.out.println("went on");
        });
        goes = 1;
        synchronized (MONITOR) {
            told = true;
            MONITOR.notify();
        }
        v.join();
    }

    static class Waits {
        public static void main(String[] args) throws InterruptedException {
            waits(0);
        }
    }

    static class WaitsAWhile {
        public static void main(String[] args) throws InterruptedException {
            waits(5);
        }
    }

    /** Main has it twice more, so the virtual thread may find it taken again. */
    static class Enters {
        public static void main(String[] args) throws InterruptedException {
            Thread v;
            synchronized (MONITOR) {
                v = Thread.startVirtualThread(() -> {
                    in = 1;
                    synchronized (MONITOR) {
                        System.out.println("went on");
                    }
                });
                goes = 1;
            }
            for (int i = 0; i < 2; i++) {
                synchronized (MONITOR) {
                    told = true;
                }
            }
            v.join();
        }
    }
}
