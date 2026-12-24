package examples.faults;

/** Small checks of where injected faults come from. */
public final class Basics {
    private Basics() {}

    /** Five allocations, each caught: how many failed, and with what. */
    public static String allocations() {
        int failed = 0;
        String last = "";
        for (int i = 0; i < 5; i++) {
            try {
                int[] a = new int[i + 1];
                a[0] = i;
            } catch (OutOfMemoryError e) {
                failed++;
                last = e.getMessage();
            }
        }
        return failed + " " + last;
    }

    static int counter;

    /** Five field updates, each caught: how many an asynchronous VM error stopped, and the counter after. */
    public static String accesses() {
        int failed = 0;
        for (int i = 0; i < 5; i++) {
            try {
                counter = counter + 1;
            } catch (InternalError e) {
                failed++;
            }
        }
        return failed + " failed, counter " + counter;
    }

    public static String calls() {
        try {
            return callee();
        } catch (StackOverflowError e) {
            return "overflowed";
        }
    }

    static final class Config {
        static final String VALUE = String.valueOf(42);
    }

    /** Uses a class twice: a failed static initialiser is remembered. */
    public static String classInit() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            try {
                out.append(Config.VALUE);
            } catch (Throwable t) {
                out.append(t.getClass().getSimpleName());
            }
            out.append(' ');
        }
        return out.toString().trim();
    }

    public static String threadStart() throws InterruptedException {
        Thread t = new Thread(() -> {});
        try {
            t.start();
        } catch (OutOfMemoryError e) {
            return "not started: " + t.getState() + ", " + e.getMessage().startsWith("unable to create native thread");
        }
        t.join();
        return "started";
    }

    private static String callee() {
        return "returned";
    }
}
