package probe.left;

import nz.rd.determino.guest.Search;

/**
 * Two reads of a plain field with a hand-over to another thread, which writes it, and back between them, all by plain
 * fields. On x86-64 no two accesses of {@code x} race there by what the processor may do. A compiler may still give
 * the second read the first's value: {@code 0,1,0}.
 */
public class KnownValue {
    static int x;
    static int y;
    static int z;
    static int first;
    static int back;
    static int second = 9;

    public static Object run() throws Exception {
        Thread a = new Thread() {
            @Override
            public void run() {
                int r1 = x;
                y = 1;
                int r2 = z;
                if (r2 == 1) {
                    int r3 = x;
                    second = r3;
                }
                first = r1;
                back = r2;
            }
        };
        Thread b = new Thread() {
            @Override
            public void run() {
                if (y == 1) {
                    x = 1;
                    z = 1;
                }
            }
        };
        a.start();
        b.start();
        Search.from();
        a.join();
        b.join();
        Search.until();
        return first + "," + back + "," + second;
    }
}
