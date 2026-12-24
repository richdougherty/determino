package examples.time;

/** Timeouts the JDK refuses: negative ones, and nanoseconds out of range. Prints what each call threw. */
public class BadTimeouts {
    interface Call {
        void run() throws InterruptedException;
    }

    static final Object lock = new Object();

    static void tryIt(String name, Call c) {
        String out;
        try {
            c.run();
            out = "returned";
        } catch (IllegalArgumentException e) {
            out = e.getMessage();
        } catch (Exception e) {
            out = e.toString();
        }
        System.out.println(name + ": " + out);
    }

    public static void main(String[] args) throws InterruptedException {
        Thread t = new Thread(() -> {});
        t.start();
        t.join();
        tryIt("sleep(-1)", () -> Thread.sleep(-1));
        tryIt("sleep(MIN)", () -> Thread.sleep(Long.MIN_VALUE));
        tryIt("sleep(-1, 0)", () -> Thread.sleep(-1, 0));
        tryIt("sleep(0, -1)", () -> Thread.sleep(0, -1));
        tryIt("sleep(0, 1000000)", () -> Thread.sleep(0, 1_000_000));
        tryIt("wait(-1)", () -> {
            synchronized (lock) {
                lock.wait(-1);
            }
        });
        tryIt("wait(-1) unowned", () -> lock.wait(-1));
        tryIt("wait(0, 1000000)", () -> {
            synchronized (lock) {
                lock.wait(0, 1_000_000);
            }
        });
        tryIt("join(-1)", () -> t.join(-1));
        tryIt("join(0, -1)", () -> t.join(0, -1));
    }
}
