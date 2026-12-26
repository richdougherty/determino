// flags: ; seconds: 240; arguments: joined | wait | gather
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What a compiler makes of reads that stand close together and of loops over a plain field. The parts:
 * <ul>
 * <li>joined: r1 = v; r2 = p; r3 = v against v = 1; p = 1, with v volatile and p plain. 0,1,0 needs the two reads of v made as one
 * <li>wait: a loop with a limit that waits for a plain field; does it see the write?
 * <li>gather: a loop that adds 1 to a plain field; how many of the values does another thread see?
 * </ul>
 */
public class ReadsAndLoops {
    private static final class Cell {
        volatile int v;
        long apart0, apart1, apart2, apart3, apart4, apart5, apart6, apart7;
        int p;
    }

    private static volatile Cell[] cells;
    private static volatile int go;
    private static volatile int done;

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "joined" -> joined(8000, 1000);
            case "wait" -> waits(20);
            case "gather" -> gather();
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    private static int read(Cell c) {
        int r1 = c.v;
        int r2 = c.p;
        int r3 = c.v;
        return r1 * 100 + r2 * 10 + r3;
    }

    private static void joined(int rounds, int n) {
        daemon(() -> {
            for (int k = 1; k <= rounds; k++) {
                while (go < k) {
                    Thread.onSpinWait();
                }
                for (Cell c : cells) {
                    c.v = 1;
                    c.p = 1;
                }
                done = k;
            }
        });
        TreeMap<String, Integer> count = new TreeMap<>();
        int[] got = new int[n];
        for (int k = 1; k <= rounds; k++) {
            Cell[] fresh = new Cell[n];
            for (int i = 0; i < n; i++) {
                fresh[i] = new Cell();
            }
            cells = fresh;
            go = k;
            for (int i = n - 1; i >= 0; i--) { // towards the writer, so that they meet
                got[i] = read(fresh[i]);
            }
            while (done < k) {
                Thread.onSpinWait();
            }
            for (int g : got) {
                count.merge("%03d".formatted(g), 1, Integer::sum);
            }
        }
        System.out.println("joined, r1 r2 r3: " + count);
    }

    /** The turns it waited, or -1 if it made them all without seeing the write. */
    private static long await(Cell c, long most) {
        long turns = 0;
        while (c.p == 0) {
            if (++turns > most) {
                return -1;
            }
        }
        return turns;
    }

    private static void waits(int rounds) throws Exception {
        Cell never = new Cell();
        for (int i = 0; i < 20_000; i++) {
            await(never, 100);
        }
        int seen = 0;
        for (int k = 0; k < rounds; k++) {
            Cell c = new Cell();
            Thread writer = daemon(() -> {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                c.p = 1;
            });
            if (await(c, 3_000_000_000L) >= 0) {
                seen++;
            }
            writer.join();
        }
        System.out.println("wait: saw the write in " + seen + " of " + rounds + ", else went on to the limit");
    }

    private static void add(Cell c, int n) {
        for (int i = 0; i < n; i++) {
            c.p += 1;
        }
    }

    private static void gather() throws Exception {
        Cell warm = new Cell();
        for (int i = 0; i < 20_000; i++) {
            add(warm, 100);
        }
        for (int n : new int[] {1000, 1_000_000, 100_000_000, 1_000_000_000}) {
            Cell c = new Cell();
            Thread adder = daemon(() -> add(c, n));
            TreeSet<Integer> seen = new TreeSet<>();
            while (adder.isAlive()) {
                int p = c.p;
                if (seen.size() < 100_000) {
                    seen.add(p);
                }
            }
            seen.add(c.p);
            System.out.println("gather " + n + ": " + seen.size() + " values seen, the first " + seen.stream().limit(4).toList());
        }
    }

    private static Thread daemon(Runnable body) {
        Thread t = new Thread(body);
        t.setDaemon(true);
        t.start();
        return t;
    }
}
