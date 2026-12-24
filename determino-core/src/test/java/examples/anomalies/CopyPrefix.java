package examples.anomalies;

/**
 * A reader that assumes a racing {@code System.arraycopy} has copied a prefix: having seen the last element copied,
 * it takes the first as copied too. Under sequential consistency with an ascending copy that holds; a copy stub that
 * goes backward, or does its tail first, breaks it ({@code 1 0}).
 */
public final class CopyPrefix {
    private CopyPrefix() {}

    public static String run() throws InterruptedException {
        int[] shared = new int[4];
        int[] ones = {1, 1, 1, 1};
        int[] seen = new int[2];
        Thread writer = new Thread(() -> System.arraycopy(ones, 0, shared, 0, 4));
        Thread reader = new Thread(() -> {
            seen[0] = shared[3];
            seen[1] = shared[0];
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return seen[0] + " " + seen[1];
    }
}
