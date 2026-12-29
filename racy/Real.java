import java.util.Map;
import java.util.TreeMap;

/** Real CLASS FIRST LAST ROUNDS: runs the two-thread programs CLASS$P{FIRST..LAST-1} that scripts/raceless_programs.py
 * wrote on this JVM, ROUNDS times each, the two methods on two threads that stay, and prints what was seen:
 * one line `P3 0,1 110000 12345` for each outcome, with how often. It stands in the programs' own package, so that it
 * can call what Shapes.Shape keeps to itself. */
public class Real {
    static volatile Shapes.Shape now;
    static volatile int round;
    static volatile int doneA, doneB;
    static volatile boolean over;

    public static void main(String[] args) throws Exception {
        String name = args[0];
        int first = Integer.parseInt(args[1]), last = Integer.parseInt(args[2]), rounds = Integer.parseInt(args[3]);
        Thread a = new Thread(() -> {
            int seen = 0;
            while (!over) {
                int r = round;
                if (r == seen) { Thread.onSpinWait(); continue; }
                seen = r;
                Shapes.Shape s = now;
                // One of the two begins a little later, now this one, now the other, so that not only the first statements meet.
                for (int k = (r * 31 >>> 2) % 24 - 8; k > 0; k--) Thread.onSpinWait();
                s.r = s.a();
                doneA = r;
            }
        });
        Thread b = new Thread(() -> {
            int seen = 0;
            while (!over) {
                int r = round;
                if (r == seen) { Thread.onSpinWait(); continue; }
                seen = r;
                Shapes.Shape s = now;
                for (int k = (r * 17 >>> 3) % 24 - 8; k > 0; k--) Thread.onSpinWait();
                s.s = s.b();
                doneB = r;
            }
        });
        a.setDaemon(true);
        b.setDaemon(true);
        a.start();
        b.start();
        int r = 0;
        for (int p = first; p < last; p++) {
            var maker = Class.forName(name + "$P" + p).getDeclaredConstructor();
            maker.setAccessible(true);
            Map<String, Integer> seen = new TreeMap<>();
            long ends = System.nanoTime() + 60_000_000_000L;
            for (int i = 0; i < rounds && System.nanoTime() < ends; i++) {
                Shapes.Shape s = (Shapes.Shape) maker.newInstance();
                now = s;
                round = ++r;
                while (doneA != r || doneB != r) Thread.onSpinWait();
                seen.merge(s.end(), 1, Integer::sum);
            }
            for (var e : seen.entrySet()) System.out.println("P" + p + " " + e.getKey() + " " + e.getValue());
        }
        over = true;
    }
}
