package probe.cov;

/** A virtual thread. */
public class Virtual {
    public static Object run() throws Exception {
        int[] x = new int[1];
        Thread t = Thread.ofVirtual().start(() -> x[0] = 42);
        t.join();
        return "" + x[0] + t.isVirtual();
    }
}
