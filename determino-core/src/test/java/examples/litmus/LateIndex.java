package examples.litmus;

import java.lang.invoke.VarHandle;

/** As {@link ArrayIndexes}, with more between the read of the index and that of the element. */
public final class LateIndex {
    private LateIndex() {}

    private static final class Shared {
        int index;
        volatile int last;
    }

    /** The reader reads the index twice and uses the second. {@code written} is the writer's element. */
    public static String readTwice(int written) throws InterruptedException {
        Shared s = new Shared();
        int[] data = {7, 0};
        int[] seen = new int[2];
        Thread writer = new Thread(() -> {
            data[1] = written;
            VarHandle.fullFence();
            s.index = 1;
        });
        Thread reader = new Thread(() -> {
            int first = s.index;
            int i = s.index;
            seen[0] = first & i;
            seen[1] = data[i];
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return seen[0] + " " + seen[1];
    }

    /** Between the two the reader reads a volatile, which C2 may put ahead of the index: the third number. */
    public static String volatileBetween(int written) throws InterruptedException {
        Shared s = new Shared();
        int[] data = {7, 0};
        int[] seen = new int[3];
        Thread writer = new Thread(() -> {
            data[1] = written;
            s.last = 1;
            s.index = 1;
        });
        Thread reader = new Thread(() -> {
            int i = s.index;
            seen[2] = s.last;
            seen[0] = i;
            seen[1] = data[i];
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return seen[0] + " " + seen[1] + " " + seen[2];
    }
}
