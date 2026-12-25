package probe;

/** A box published by a plain store; the reader reads its field only if it saw the box. On ARM it may read 0. */
public class GuardedPublish {
    static class Box {
        int f;
    }

    static Box x;
    static int seen = -1;

    public static Object run() throws Exception {
        Thread a = new Thread(() -> {
            Box b = new Box();
            b.f = 1;
            x = b;
        });
        Thread c = new Thread(() -> {
            Box r = x;
            if (r != null) {
                seen = r.f;
            }
        });
        a.start();
        c.start();
        a.join();
        c.join();
        return "" + seen;
    }
}
