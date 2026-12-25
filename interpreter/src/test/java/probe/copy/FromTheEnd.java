package probe.copy;

/**
 * A copy one place upwards inside one array, and a reader of the last and then the first destination element. The
 * copy stores from the end (spec/copies-and-fills.md CF3), so even where a thread's stores are seen in the order
 * made (x86-64) the reader can find the last element new and the first still old.
 */
public class FromTheEnd {
    public static Object run() throws Exception {
        int[] a = new int[30];
        for (int i = 0; i < a.length; i++) {
            a[i] = i + 1;
        }
        int[] seen = new int[2];
        Thread copier = new Thread(() -> System.arraycopy(a, 0, a, 1, 29));
        Thread reader = new Thread(() -> {
            seen[0] = a[29];
            seen[1] = a[1];
        });
        copier.start();
        reader.start();
        copier.join();
        reader.join();
        return (seen[0] == 29 ? "last new" : "last old") + "," + (seen[1] == 1 ? "first new" : "first old");
    }
}
