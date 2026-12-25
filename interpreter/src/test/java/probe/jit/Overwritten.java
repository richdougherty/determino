package probe.jit;

/**
 * A thread stores 1 and then 2 to a plain field; another reads it. As written the reader can see 1. Compiled by C2
 * the first store may never be made (corpus/hotspot-c2-elim E11), and then nobody ever sees 1.
 */
public class Overwritten {
    static int x;
    static int seen;

    public static Object run() throws Exception {
        Thread w = new Thread(Overwritten::write);
        Thread r = new Thread(() -> seen = x);
        w.start();
        r.start();
        w.join();
        r.join();
        return "" + seen;
    }

    static void write() {
        x = 1;
        x = 2;
    }
}
