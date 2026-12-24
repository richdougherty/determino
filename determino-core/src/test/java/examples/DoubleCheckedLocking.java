package examples;

/**
 * The famous broken lazy initialisation. Without volatile on {@code instance}, a thread can see the
 * reference before the constructor's write to {@code value}.
 */
public class DoubleCheckedLocking {
    static final class Helper {
        int value;

        Helper() {
            value = 42;
        }
    }

    private static final Object lock = new Object();
    static Helper instance;

    static Helper get() {
        if (instance == null) {
            synchronized (lock) {
                if (instance == null) {
                    instance = new Helper();
                }
            }
        }
        return instance;
    }

    public static void main(String[] args) throws InterruptedException {
        int[] seen = new int[2];
        Thread a = new Thread(() -> seen[0] = get().value);
        Thread b = new Thread(() -> seen[1] = get().value);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(seen[0] + " " + seen[1]);
    }
}
