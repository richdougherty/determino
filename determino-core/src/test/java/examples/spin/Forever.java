package examples.spin;

/** A program that waits for ever, politely: every second it looks for work that never comes. */
public final class Forever {
    private Forever() {}

    static volatile boolean work;

    public static String poll() throws InterruptedException {
        while (!work) {
            Thread.sleep(1000);
        }
        return "worked";
    }

    /** A loop of its own that touches nothing shared, for a billion turns and more. */
    public static String counts() {
        int x = 1;
        while (x != 0) {
            x = x * 31 + 1;
        }
        return "never";
    }
}
