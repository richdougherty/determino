package probe.ctl;

/** A thread that reads another's write after its own has had its own overwritten: read 2 with 1 left at the end, never. */
public class CoWR {
    static int x, r;

    public static Object run() throws Exception {
        Thread a = new Thread(() -> {
            x = 1;
            r = x;
        });
        Thread b = new Thread(() -> x = 2);
        a.start();
        b.start();
        a.join();
        b.join();
        return "read " + r + " left " + x;
    }
}
