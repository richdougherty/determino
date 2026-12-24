package examples.jdk;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

/**
 * Threads that use two lists, two volatile fields, two plain ones and a lock, as a string says: a thread a part between bars,
 * main's first, a letter a step. Main joins the threads, unless its part starts with {@code d}, for daemons.
 */
public class RandomUses {
    /** The letters a program is made of, besides the brackets of the lock and {@code x}, which throws. */
    public static final String LETTERS = "vVwWippPPqqQQaassbbttnncm";

    private static volatile int v, w;
    private static int p, q;

    private final List<Integer> a = new ArrayList<>(), b = new LinkedList<>();

    public static String run(String program) throws InterruptedException {
        String[] parts = program.split("\\|");
        boolean daemons = parts[0].startsWith("d");
        RandomUses shared = new RandomUses();
        int[][] saw = new int[parts.length][1];
        Thread[] threads = new Thread[parts.length - 1];
        for (int i = 0; i < threads.length; i++) {
            int n = i + 1;
            threads[i] = new Thread(() -> shared.steps(parts[n], 0, saw[n]));
            threads[i].setDaemon(daemons);
            threads[i].start();
        }
        shared.steps(parts[0], 0, saw[0]);
        if (!daemons) {
            for (Thread t : threads) {
                t.join();
            }
        }
        StringBuilder s = new StringBuilder();
        for (int[] one : saw) {
            s.append(one[0]).append(' ');
        }
        return s.toString();
    }

    /** Takes the steps from the {@code i}th letter to the bracket that ends them; where they ended. */
    private int steps(String part, int i, int[] saw) {
        while (i < part.length()) {
            switch (part.charAt(i++)) {
                case 'v' -> saw[0] = saw[0] * 3 + v;
                case 'V' -> v = 1;
                case 'w' -> saw[0] = saw[0] * 3 + w;
                case 'W' -> w = 1;
                case 'i' -> v++;
                case 'p' -> saw[0] = saw[0] * 3 + p;
                case 'P' -> p = 1;
                case 'q' -> saw[0] = saw[0] * 3 + q;
                case 'Q' -> q = 1;
                case 'a' -> a.add(1);
                case 's' -> a.size();
                case 'b' -> b.add(1);
                case 't' -> b.size();
                case 'n' -> i += v != 0 ? 1 : 0; // The next step only if v is unset; for c, if it is set; for m, if w is.
                case 'c' -> i += v == 0 ? 1 : 0;
                case 'm' -> i += w == 0 ? 1 : 0;
                case 'x' -> throw new IllegalStateException("x");
                case '(' -> {
                    synchronized (this) {
                        i = steps(part, i, saw);
                    }
                }
                case ')' -> {
                    return i;
                }
                default -> {}
            }
        }
        return i;
    }
}
