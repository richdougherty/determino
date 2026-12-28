/** One stores in an array what another copies over it. */
public class Copied {
    static final int[] from = {-1}, to = new int[1];

    public static void main(String[] args) throws Exception {
        boolean first = args.length > 0;
        System.arraycopy(from, 0, new int[1], 0, 1);
        Thread a = new Thread(() -> {
            if (first) to[0] = 0x01010101;
            System.arraycopy(from, 0, to, 0, 1);
        });
        Thread b = new Thread(() -> {
            if (first) System.out.println(Integer.toHexString(to[0]));
            else to[0] = 1;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        if (!first) {
            Thread c = new Thread(() -> System.out.println(to[0]));
            c.start();
            c.join();
        }
    }
}
