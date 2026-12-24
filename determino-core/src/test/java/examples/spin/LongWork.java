package examples.spin;

/** Work that ends, in more steps than its run is given: a loop that fills, one that counts, one over both. */
public class LongWork {
    static volatile int done;

    public static String run(int rounds) {
        int[] cells = new int[8];
        for (int r = 0; r < rounds; r++) {
            for (int i = 0; i < cells.length; i++) {
                cells[i] += r;
            }
            int sum = 0;
            for (int i = 0; i < cells.length; i++) {
                sum += cells[i];
            }
            done = sum;
        }
        return "done";
    }
}
