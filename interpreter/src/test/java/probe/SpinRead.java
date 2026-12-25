package probe;

/** A thread goes round on a plain read until another writes it. Interpreted, the loop ends once the write is seen. */
public class SpinRead {
    static boolean go;

    public static Object run() throws InterruptedException {
        Thread other = new Thread(() -> go = true);
        other.start();
        while (!go) {
        }
        return "seen";
    }
}
