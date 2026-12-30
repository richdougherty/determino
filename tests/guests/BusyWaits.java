import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

/** A thread asks again and again whether it may go on, and nobody ever says so. Another does work that has no end; and one waits
  * for the clock to go past its deadline. */
public class BusyWaits {
    static final AtomicBoolean open = new AtomicBoolean();
    static int count;

    static boolean isOpen() {
        return open.get();
    }

    static void poll() {
        while (!isOpen()) {
            Thread.onSpinWait();
        }
    }

    static void work() {
        while (true) {
            count++;
        }
    }

    /** Waits for exactly the deadline, and there finds that it is not over yet. */
    static void waitsForTheClock() {
        long deadline = System.nanoTime() + 1_000_000;
        while (deadline - System.nanoTime() >= 0) {
            LockSupport.parkNanos(deadline - System.nanoTime());
        }
    }

    public static void main(String[] args) {
        if (args[0].equals("clock")) {
            waitsForTheClock();
            return;
        }
        new Thread(args[0].equals("poll") ? BusyWaits::poll : BusyWaits::work, args[0]).start();
    }
}
