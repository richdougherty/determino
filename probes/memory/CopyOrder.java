// flags: ; seconds: 300; arguments: copy 16 -1 0 2000000 | fill 16 -1 0 2000000 | loop 16 -1 0 2000000 | copyJ 8 -1 0 2000000 | fillJ 8 -1 0 2000000 | loopJ 8 -1 0 2000000
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;

/**
 * Does a copy or a fill store its elements in ascending order? One thread, round after round, makes every element of
 * {@code dst} the round's number (by System.arraycopy from an array of its own, by Arrays.fill, or by a loop). Another
 * reads two elements, each with a volatile-mode read so that the two reads keep their order, and counts how often the
 * element read second is older than the one read first.
 *
 *   java CopyOrder <copy|fill|loop|copyJ|fillJ|loopJ> <n> <first> <second> <rounds>      (J: long[] in place of int[])
 *
 * With <first> negative: every pair, higher element first, {@code rounds} rounds each.
 *
 * "older second" with first > second: the higher element had the new value while the lower one still had the old,
 * which an element-by-element copy in ascending order cannot give on a processor that keeps one thread's stores in
 * order (x86-64). With first < second it is the control: an ascending copy caught half-way.
 */
public class CopyOrder {
    static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
    static final VarHandle LONGS = MethodHandles.arrayElementVarHandle(long[].class);
    static int[] dst, src;
    static long[] dstJ, srcJ;
    static volatile boolean done;
    static long pairs, older, newer;
    static int base; // rounds made so far: values only ever rise

    /** The plain loop, a method of its own. */
    static void loop(int[] a, int n, int v) { for (int i = 0; i < n; i++) { a[i] = v; } }

    static void loop(long[] a, int n, long v) { for (int i = 0; i < n; i++) { a[i] = v; } }

    static void write(String how, int n, int rounds) {
        int[] d = dst, s = src;
        int from = base;
        base += rounds;
        for (int r = from + 1; r <= from + rounds; r++) {
            switch (how) {
                case "copy" -> { Arrays.fill(s, r); System.arraycopy(s, 0, d, 0, n); }
                case "fill" -> Arrays.fill(d, 0, n, r);
                default -> loop(d, n, r);
            }
        }
    }

    static void writeJ(String how, int n, int rounds) {
        long[] d = dstJ, s = srcJ;
        int from = base;
        base += rounds;
        for (int r = from + 1; r <= from + rounds; r++) {
            switch (how) {
                case "copyJ" -> { Arrays.fill(s, r); System.arraycopy(s, 0, d, 0, n); }
                case "fillJ" -> Arrays.fill(d, 0, n, r);
                default -> loop(d, n, r);
            }
        }
    }

    static void readJ(int first, int second) {
        long[] d = dstJ;
        long p = 0, o = 0, w = 0;
        while (!done) {
            long x = (long) LONGS.getVolatile(d, first);
            long y = (long) LONGS.getVolatile(d, second);
            p++;
            if (y < x) { o++; } else if (y > x) { w++; }
        }
        pairs = p; older = o; newer = w;
    }

    static void read(int first, int second) {
        int[] d = dst;
        long p = 0, o = 0, w = 0;
        while (!done) {
            int x = (int) INTS.getVolatile(d, first);
            int y = (int) INTS.getVolatile(d, second);
            p++;
            if (y < x) { o++; } else if (y > x) { w++; }
        }
        pairs = p; older = o; newer = w;
    }

    public static void main(String[] args) throws Exception {
        String how = args[0];
        int n = Integer.parseInt(args[1]), first = Integer.parseInt(args[2]), second = Integer.parseInt(args[3]), rounds = Integer.parseInt(args[4]);
        boolean longs = how.endsWith("J");
        dst = new int[n]; src = new int[n]; dstJ = new long[n]; srcJ = new long[n];
        if (longs) { writeJ(how, n, 20_000); } else { write(how, n, 20_000); } // warm up alone
        if (first < 0) { // every pair with the higher element read first; prints those where the lower one was older
            for (int f = 1; f < n; f++) {
                for (int g = 0; g < f; g++) {
                    int hi = f, lo = g;
                    done = false;
                    Thread t = new Thread(() -> { if (longs) { readJ(hi, lo); } else { read(hi, lo); } });
                    t.start();
                    if (longs) { writeJ(how, n, rounds); } else { write(how, n, rounds); }
                    done = true;
                    t.join();
                    if (older > 0) {
                        System.out.println(how + " n=" + n + " read " + hi + " then " + lo + ": pairs " + pairs + ", second older " + older);
                    }
                }
            }
            System.out.println(how + " n=" + n + ": every pair read");
            return;
        }
        Thread reader = new Thread(() -> { if (longs) { readJ(first, second); } else { read(first, second); } });
        reader.start();
        Thread.sleep(200);
        if (longs) { writeJ(how, n, rounds); } else { write(how, n, rounds); }
        done = true;
        reader.join();
        System.out.println(how + " n=" + n + " read " + first + " then " + second + ": pairs " + pairs + ", second older " + older + ", second newer " + newer);
    }
}
