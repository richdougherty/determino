/**
 * A timer that never stops: wakes every 100 milliseconds for ever, as a wheel timer's thread does. With an argument, it
 * first fills so many megabytes of memory, which makes a copy of its world take that much longer.
 */
public class Ticks {
    static byte[][] kept;

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            kept = new byte[Integer.parseInt(args[0])][];
            for (int i = 0; i < kept.length; i++) {
                kept[i] = new byte[1 << 20];
                for (int at = 0; at < kept[i].length; at += 4096) {
                    kept[i][at] = 1;
                }
            }
            System.out.println("filled");
        }
        for (long ticks = 0; ; ticks++) {
            Thread.sleep(100);
        }
    }
}
