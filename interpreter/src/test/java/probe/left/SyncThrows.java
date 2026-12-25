package probe.left;

/**
 * Two threads call a synchronized method that writes a shared field and leaves by an exception. The monitor was let
 * go inside the step the throw fell into, which had offered something else; now leaving so asks, as a return does.
 */
public class SyncThrows {
    static int x;
    static volatile int seen;

    static synchronized void add() {
        x++;
        throw new IllegalStateException();
    }

    static void go() {
        try {
            add();
        } catch (IllegalStateException e) {
            seen += x;
        }
    }

    public static Object run() throws Exception {
        x = 0;
        Thread a = new Thread(SyncThrows::go);
        Thread b = new Thread(SyncThrows::go);
        a.start();
        b.start();
        a.join();
        b.join();
        return x + " " + seen;
    }
}
