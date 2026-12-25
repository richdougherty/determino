package examples.litmus;

import java.lang.invoke.VarHandle;

/**
 * Message passing where the reader finds the data by what it read: the writer fills an array's element, fences, and
 * writes the element's index, 1. The reader reads the index and that element. {@code 1 0} would be a load done before
 * the one that gave its address.
 */
public final class ArrayIndexes {
    private ArrayIndexes() {}

    private static final class Shared {
        final int[] data = {7, 0, 7, 7};
        int index;
        long wide;
        final int[] indexes = {0};
        final int[] pair = {0, 1};
        int seen;
        int read;
    }

    private interface Reader {
        void read(Shared s, int[] data);
    }

    private static String run(Reader reader) throws InterruptedException {
        Shared s = new Shared();
        int[] data = s.data;
        int[] indexes = s.indexes;
        Thread writer = new Thread(() -> {
            data[1] = 1;
            VarHandle.fullFence();
            s.index = 1;
            s.wide = 1;
            indexes[0] = 1;
        });
        Thread other = new Thread(() -> reader.read(s, data));
        writer.start();
        other.start();
        writer.join();
        other.join();
        return s.seen + " " + s.read;
    }

    public static String index() throws InterruptedException {
        return run((s, data) -> {
            int i = s.index;
            s.seen = i;
            s.read = data[i];
        });
    }

    /** {@link #index}, with nothing stored until both have been read. */
    public static String indexStoredLate() throws InterruptedException {
        return run((s, data) -> {
            int i = s.index;
            int read = data[i];
            s.seen = i;
            s.read = read;
        });
    }

    public static String masked() throws InterruptedException {
        return run((s, data) -> {
            int i = s.index;
            s.seen = i;
            s.read = data[(i + 4) & 3];
        });
    }

    public static String remainder() throws InterruptedException {
        return run((s, data) -> {
            long i = s.wide;
            s.seen = (int) i;
            s.read = data[(int) (i % 4)];
        });
    }

    public static String floorMod() throws InterruptedException {
        return run((s, data) -> {
            int i = s.index;
            s.seen = i;
            s.read = data[Math.floorMod(i, 4)];
        });
    }

    /** The index is an element itself. */
    public static String element() throws InterruptedException {
        return run((s, data) -> {
            int i = s.indexes[0];
            s.seen = i;
            s.read = data[i];
        });
    }

    /** The index goes through a method's parameter. */
    public static String parameter() throws InterruptedException {
        return run((s, data) -> {
            int i = s.index;
            s.seen = i;
            s.read = at(data, i);
        });
    }

    private static int at(int[] data, int i) {
        return data[i];
    }

    /**
     * Two indexes and their elements, the second pair the same whatever the writer does: nothing orders it after the
     * first pair, so {@code 2 0} is the first index new and the second element old.
     */
    public static String loop() throws InterruptedException {
        return runTwo((s, data) -> {
            for (int k = 0; k < 2; k++) {
                int i = s.pair[k];
                s.seen = k == 0 ? i : s.seen;
                s.read = data[i];
            }
        });
    }

    /** {@link #loop}, with an instruction for each load. */
    public static String unrolled() throws InterruptedException {
        return runTwo((s, data) -> {
            int i = s.pair[0];
            s.seen = i;
            s.read = data[i];
            int j = s.pair[1];
            s.read = data[j];
        });
    }

    private static String runTwo(Reader reader) throws InterruptedException {
        Shared s = new Shared();
        int[] data = s.data;
        int[] pair = s.pair;
        Thread writer = new Thread(() -> {
            data[1] = 1;
            VarHandle.fullFence();
            pair[0] = 2;
        });
        Thread other = new Thread(() -> reader.read(s, data));
        writer.start();
        other.start();
        writer.join();
        other.join();
        return s.seen + " " + s.read;
    }

    /** The element is read whatever the index: nothing orders the two loads. */
    public static String unrelated() throws InterruptedException {
        return run((s, data) -> {
            s.seen = s.index;
            s.read = data[1];
        });
    }
}
