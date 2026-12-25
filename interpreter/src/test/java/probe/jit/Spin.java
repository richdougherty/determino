package probe.jit;

/**
 * A thread waits for a plain field in an empty loop. As written it always ends. Compiled by C2 the field is read once
 * before the loop (corpus/hotspot-c2-elim E44), and a thread that read false never ends.
 */
public class Spin {
    static boolean done;

    public static Object run() throws Exception {
        Thread t = new Thread(Spin::spin);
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
