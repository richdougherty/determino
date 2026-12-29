import java.util.concurrent.CountDownLatch;

/// A thread that wakes every half minute for ever, as a pool's sweeper does, and a main thread that waits for what
/// never comes: a run of this program never rests while time may go by.
public class Sweeps {
    static volatile long sweeps;

    public static void main(String[] args) throws InterruptedException {
        Thread sweeper = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(30_000);
                } catch (InterruptedException e) {
                    return;
                }
                sweeps++;
            }
        }, "sweeper");
        sweeper.setDaemon(true);
        sweeper.start();
        new CountDownLatch(1).await();
    }
}
