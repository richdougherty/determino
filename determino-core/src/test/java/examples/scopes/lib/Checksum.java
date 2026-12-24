package examples.scopes.lib;

/**
 * A library the program uses, known to be correct: each thread sums its own array, and the result goes into
 * statistics fields that nothing reads under a race that matters.
 */
public final class Checksum {
    private static int calls;
    private static int lastSeed;
    private static int largest;

    private Checksum() {}

    public static int of(int seed) {
        int[] data = new int[6];
        for (int i = 0; i < data.length; i++) {
            data[i] = seed + i;
        }
        int sum = 0;
        for (int v : data) {
            sum += v;
        }
        // Racy, and harmless: statistics.
        calls = calls + 1;
        lastSeed = seed;
        if (sum > largest) {
            largest = sum;
        }
        return sum;
    }
}
