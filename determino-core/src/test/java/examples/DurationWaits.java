package examples;

import java.time.Duration;

/** Thread.join(Duration) and Thread.sleep(Duration) at their edges: zero, negative, less than a millisecond, unstarted. */
public class DurationWaits {
    public static void main(String[] args) throws Exception {
        Object lock = new Object();
        Thread waiter = new Thread(() -> {
            synchronized (lock) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    // Done.
                }
            }
        });
        waiter.start();
        long t0 = System.nanoTime();
        boolean zero = waiter.join(Duration.ZERO);
        boolean negative = waiter.join(Duration.ofMillis(-5));
        long t1 = System.nanoTime();
        String unstarted;
        try {
            new Thread(() -> {}).join(Duration.ofMillis(1));
            unstarted = "returned";
        } catch (IllegalThreadStateException e) {
            unstarted = "IllegalThreadStateException";
        }
        Thread.sleep(Duration.ofMillis(-1));
        long t2 = System.nanoTime();
        Thread.sleep(Duration.ofNanos(500));
        long t3 = System.nanoTime();
        waiter.interrupt();
        boolean ended = waiter.join(Duration.ofSeconds(10));
        System.out.println("join(0)=" + zero + " join(-5ms)=" + negative + " waited=" + (t1 - t0 > 0) + " unstarted " + unstarted
                + " sleep(-1ms) waited=" + (t2 - t1 > 0) + " sleep(500ns) waited=" + (t3 - t2 >= 500) + " ended=" + ended);
    }
}
