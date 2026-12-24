package examples.cost;

/**
 * One thread reads a plain field of each of many new objects, then a volatile field: under the JMM each object's field
 * is a new location the thread has read, and each volatile read is a compiler barrier. Prints the sum.
 */
public final class FreshObjects {
    private FreshObjects() {}

    static final class Box {
        int value;

        Box(int value) {
            this.value = value;
        }
    }

    static volatile int flag;

    public static String run(int count) {
        long sum = 0;
        for (int i = 0; i < count; i++) {
            Box b = new Box(i);
            sum += b.value;
            sum += flag;
        }
        return "sum=" + sum;
    }

    /** A full fence after each object, as every character that a {@code StringReader} gives makes one: it locks. */
    public static String fenced(int count) {
        long sum = 0;
        for (int i = 0; i < count; i++) {
            int[] made = {i};
            sum += made[0];
            java.lang.invoke.VarHandle.fullFence();
        }
        return "sum=" + sum;
    }
}
