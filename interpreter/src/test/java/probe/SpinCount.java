package probe;

/** A reader that waits, awake, for a flag and counts its turns in a field of its own; the writer sets the flag. */
public class SpinCount {
    static boolean go;
    static int spins;

    public static Object run() throws InterruptedException {
        Thread r = new Thread(() -> {
            while (!go) {
                spins++;
            }
        });
        Thread w = new Thread(() -> go = true);
        r.start();
        w.start();
        r.join();
        w.join();
        return "seen";
    }
}
