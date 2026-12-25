package examples.threads;

/** Correct programs that call deeply: on the JVM each has stack enough. */
public class DeepRecursion {
    private static int sum(int n) {
        return n == 0 ? 0 : 1 + sum(n - 1);
    }

    private static int shared;

    private static void count(int n) {
        if (n > 0) {
            shared++;
            count(n - 1);
        }
    }

    /** {@code depth} calls deep on the main thread, and on a second one. */
    public static String onTwoThreads(int depth) throws InterruptedException {
        int[] second = new int[1];
        Thread t = new Thread(() -> second[0] = sum(depth));
        t.start();
        t.join();
        return sum(depth) + " " + second[0];
    }

    /** The same with a field read and written in every call. */
    public static String withAField(int depth) throws InterruptedException {
        count(depth);
        Thread t = new Thread(() -> count(depth));
        t.start();
        t.join();
        return "" + shared;
    }

    /** A field read and written in every call, deeper than any usual stack goes: on a thread with a larger one. */
    public static String withAFieldAndAStackOfItsOwn(int depth) throws InterruptedException {
        Thread t = new Thread(null, () -> count(depth), "deep", 512L << 20);
        t.start();
        t.join();
        return "" + shared;
    }

    /** Deeper than any usual stack goes, on a thread made for that by one of the constructors or by a builder. */
    public static String onAThreadWithAStackOfItsOwn(boolean built, int depth) throws InterruptedException {
        int[] second = new int[1];
        Runnable deep = () -> second[0] = sum(depth);
        long size = 512L << 20;
        Thread t = built ? Thread.ofPlatform().stackSize(size).unstarted(deep) : new Thread(null, deep, "deep", size);
        t.start();
        t.join();
        return "" + second[0];
    }

    private static int down() {
        return 1 + down();
    }

    private static int many(int n) {
        shared++;
        shared += n;
        shared ^= n;
        return many(n + 1) + shared;
    }

    /** The same with six steps in every call. It takes a number so that it isn't among the recorded runs: its steps vary. */
    public static String overflowsWithSteps(int from) {
        try {
            many(from);
        } catch (StackOverflowError e) {
            return "caught";
        }
        return "never";
    }

    /** Overflows on purpose, on {@code threads} threads. */
    public static String overflows(int threads) throws InterruptedException {
        String[] caught = new String[threads];
        Thread[] all = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            int me = i;
            all[i] = new Thread(() -> {
                try {
                    down();
                } catch (StackOverflowError e) {
                    caught[me] = "caught";
                }
            });
        }
        for (Thread t : all) t.start();
        for (Thread t : all) t.join();
        return String.join(" ", caught);
    }

    private static final Object LOCK = new Object();

    private static void inABlock() {
        synchronized (LOCK) {
            shared++;
            inABlock();
        }
    }

    private static synchronized void inAMethod() {
        shared++;
        inAMethod();
    }

    private static void besideABlock() {
        synchronized (LOCK) {
            shared++;
        }
        besideABlock();
    }

    /** Overflows with a lock held at every level, or taken at every level; another thread can take the locks then. */
    public static String overflowsWithLocks(String how) throws InterruptedException {
        String s = "no overflow";
        try {
            switch (how) {
                case "block" -> inABlock();
                case "method" -> inAMethod();
                default -> besideABlock();
            }
        } catch (StackOverflowError e) {
            s = "caught";
        }
        Thread t = new Thread(() -> {
            synchronized (LOCK) {
                synchronized (DeepRecursion.class) {
                    shared = -1;
                }
            }
        });
        t.start();
        t.join();
        return s + " " + shared;
    }
}
