package examples;

/**
 * Two blocks on one monitor with a branch between them whose other way starts, on the same line, with a JDK static
 * the rewriter replaces: the coarsenedEnd hook goes before that instruction's replacement.
 */
public class CoarsenableThenJdkStatic {
    int a;
    int b;
    boolean flag = true;

    // @formatter:off
    void run() {
        synchronized (this) { a = 1; }
        if (flag) System.out.println("x");
        synchronized (this) { b = 1; }
    }
    // @formatter:on

    public static void main(String[] args) {
        CoarsenableThenJdkStatic c = new CoarsenableThenJdkStatic();
        c.run();
        System.out.println(c.a + " " + c.b);
    }
}
