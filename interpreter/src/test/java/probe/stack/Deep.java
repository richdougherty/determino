package probe.stack;

/**
 * How deep a method that only calls itself gets before StackOverflowError: on the main thread, on a thread asked for
 * with a small stack (Thread's stackSize), and on the main thread again.
 */
public class Deep {
    static int down(int depth) {
        try {
            return down(depth + 1);
        } catch (StackOverflowError e) {
            return depth;
        }
    }

    public static Object run() throws Exception {
        int first = down(0);
        int[] small = new int[1];
        Thread t = new Thread(null, () -> small[0] = down(0), "small", 256 * 1024);
        t.start();
        t.join();
        return first + "," + small[0] + "," + down(0);
    }
}
