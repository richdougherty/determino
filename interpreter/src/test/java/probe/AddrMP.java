package probe;

/** Message passing where the second read's address comes from the first: only the writer's stores out of order give "1,0". */
public class AddrMP {
    static final int[] cells = new int[2];
    static int index, r1 = -1, r2 = -1;

    public static Object run() throws Exception {
        Thread a = new Thread(() -> {
            cells[1] = 1;
            index = 1;
        });
        Thread c = new Thread(() -> {
            int i = index;
            r1 = i;
            r2 = cells[i];
        });
        a.start();
        c.start();
        a.join();
        c.join();
        return r1 + "," + r2;
    }
}
