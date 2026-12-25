package probe.copy;

/**
 * One thread copies three ints; another stores a new value to the middle source element; a third reads the middle
 * destination element twice. A copy that loads each element once stores one value there, so the reader never finds
 * the source's old value and then its new one. An AArch64 short copy loads and stores that element twice
 * (spec/copies-and-fills.md CF4), and the reader can.
 */
public class TwoValues {
    public static Object run() throws Exception {
        int[] src = {5, 5, 5}, dst = new int[3];
        int[] seen = new int[2];
        Thread copier = new Thread(() -> System.arraycopy(src, 0, dst, 0, 3));
        Thread writer = new Thread(() -> src[1] = 7);
        Thread reader = new Thread(() -> {
            seen[0] = dst[1];
            seen[1] = dst[1];
        });
        copier.start();
        writer.start();
        reader.start();
        copier.join();
        writer.join();
        reader.join();
        return seen[0] + "," + seen[1];
    }
}
