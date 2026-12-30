import java.util.concurrent.atomic.AtomicBoolean;

/** A thread asks again and again whether it may go on, and nobody ever says so. Another does work that has no end. */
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

    public static void main(String[] args) {
        new Thread(args[0].equals("poll") ? BusyWaits::poll : BusyWaits::work, args[0]).start();
    }
}
