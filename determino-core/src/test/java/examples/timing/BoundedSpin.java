package examples.timing;

/**
 * A thread that spins a bounded number of times with a hint before going on, as LinkedTransferQueue,
 * SynchronousQueue and Exchanger do before they park, while another waits for it with a timeout.
 */
public class BoundedSpin {
    public static String spin(int spins) throws InterruptedException {
        long start = System.nanoTime();
        Thread t = new Thread(() -> {
            for (int i = 0; i < spins; i++) {
                Thread.onSpinWait();
            }
        });
        t.start();
        t.join(10_000);
        long micros = (System.nanoTime() - start) / 1_000;
        return (t.isAlive() ? "still spinning" : "ended") + (micros < 10_000 ? " within 10 ms" : " after " + micros / 1000 + " ms");
    }
}
