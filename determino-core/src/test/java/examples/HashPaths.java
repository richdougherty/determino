package examples;

/** A thread whose way depends on the identity hash of an object that others only read ({@code HashPathsTest}). */
public final class HashPaths {
    private static final class Box {
        int value;
    }

    private final Box box = new Box();
    private final int[] table = new int[4];
    private int before;

    public static String run() throws InterruptedException {
        return new HashPaths().race();
    }

    private String race() throws InterruptedException {
        int[] saw = new int[2];
        Thread reader = new Thread(() -> {
            saw[0] = box.value;
            before = 1;
            table[1]++;
        });
        Thread hasher = new Thread(() -> table[System.identityHashCode(box) & 3]++);
        reader.start();
        hasher.start();
        reader.join();
        hasher.join();
        return table[1] + " in slot 1";
    }
}
