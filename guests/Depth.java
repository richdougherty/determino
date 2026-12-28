import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

/**
 * How many calls deep a small recursion comes before StackOverflowError. The guest of tests/stack.rs.
 *
 *   java Depth <shape> <main|thread|virtual|size=BYTES> [times]
 *
 * Prints "shape where depth depth ..." : the calls that were entered, once for each time it overflowed.
 */
public class Depth {
    static int depth;
    static int sink;

    // ---- the shapes; each adds one to depth on entry
    static void none() { depth++; none(); }

    static int one(int n) { depth++; return 1 + one(n - 1); }

    static void ten() {
        int a = depth++, b = a + 1, c = a + 2, d = a + 3, e = a + 4, f = a + 5, g = a + 6, h = a + 7, i = a + 8, j = a + 9;
        ten();
        sink = a + b + c + d + e + f + g + h + i + j;
    }

    static double wide(long l, double d) { depth++; return wide(l + 1, d + 1); }

    static synchronized void sync() { depth++; sync(); }

    static final Object LOCK = new Object();
    static void block() { depth++; synchronized (LOCK) { block(); } }

    /** Five ints lie on the operand stack below the call. */
    static int operands(int n) { depth++; return 1 + (n + (3 + (n + (5 + operands(n - 1))))); }

    /** A large max stack that isn't in use at the call. */
    static int unused(int n) {
        depth++;
        if (n == -7) return n + (n + (n + (n + (n + (n + (n + (n + (n + (n + (n + (n + sink)))))))))));
        return unused(n);
    }

    static Runnable lambda = () -> { depth++; Depth.lambda.run(); };

    static Method method;
    public static void reflect() throws Throwable { depth++; method.invoke(null); }

    static void go(String shape) throws Throwable {
        switch (shape) {
            case "none" -> none();
            case "one" -> one(0);
            case "ten" -> ten();
            case "wide" -> wide(1, 1);
            case "sync" -> sync();
            case "block" -> block();
            case "operands" -> operands(1);
            case "unused" -> unused(1);
            case "lambda" -> lambda.run();
            case "reflect" -> reflect();
            default -> throw new IllegalArgumentException(shape);
        }
    }

    public static void main(String[] args) throws Throwable {
        String shape = args[0], where = args[1];
        int times = args.length > 2 ? Integer.parseInt(args[2]) : 1;
        method = Depth.class.getMethod("reflect");
        method.setAccessible(true);
        int[] depths = new int[times];
        AtomicReference<Throwable> wrong = new AtomicReference<>();
        Runnable all = () -> {
            for (int t = 0; t < times; t++) {
                depth = 0;
                try {
                    go(shape);
                } catch (Throwable e) {
                    Throwable root = e;
                    while (root.getCause() != null) root = root.getCause();
                    if (!(root instanceof StackOverflowError)) wrong.set(e);
                }
                depths[t] = depth;
            }
        };
        if (where.equals("main")) {
            all.run();
        } else {
            Thread thread = where.equals("virtual") ? Thread.ofVirtual().unstarted(all)
                    : where.startsWith("size=") ? new Thread(null, all, "deep", Long.parseLong(where.substring(5)))
                    : new Thread(all);
            thread.start();
            thread.join();
        }
        StringBuilder out = new StringBuilder(shape + " " + where);
        for (int d : depths) out.append(' ').append(d);
        if (wrong.get() != null) out.append(" ended by ").append(wrong.get());
        System.out.println(out);
    }
}
