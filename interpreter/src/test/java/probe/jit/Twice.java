package probe.jit;

/**
 * Two reads of a plain field in a row. As written they can differ ("0,1"); compiled, the second takes the first's
 * value (corpus/hotspot-c2-elim E24), so a program that relied on seeing the change does not.
 */
public class Twice {
    static int x;
    static int a, b;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> x = 1);
        Thread r = new Thread(Twice::read);
        w.start();
        r.start();
        w.join();
        r.join();
        return a + "," + b;
    }

    static void read() {
        int first = x;
        int second = x;
        a = first;
        b = second;
    }
}
