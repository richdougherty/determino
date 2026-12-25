package probe.jit;

/** As Spin with a volatile field: every pass reads it, compiled or not. Always ends. */
public class SpinVolatile {
    static volatile boolean done;

    public static Object run() throws Exception {
        Thread t = new Thread(SpinVolatile::spin);
        t.start();
        done = true;
        t.join();
        return "ended";
    }

    static void spin() {
        while (!done) {
        }
    }
}
