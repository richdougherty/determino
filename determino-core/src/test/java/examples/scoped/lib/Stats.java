package examples.scoped.lib;

/**
 * A library the code under test calls, known to be correct enough: racy statistics in plain fields, which nothing
 * the test checks depends on.
 */
public final class Stats {
    private static int calls;
    private static int last;
    private static int largest;

    private Stats() {}

    public static void note(int n) {
        calls = calls + 1;
        last = n;
        if (n > largest) {
            largest = n;
        }
    }
}
