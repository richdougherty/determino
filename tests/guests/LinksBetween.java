/** Two threads store to one field. From a jar, the JDK's own code links the one's record between the two stores, and then the other's lambda, with the same tables. */
public class LinksBetween {
    static int left;

    record Till(int number) {
    }

    public static void main(String[] args) throws Exception {
        new Thread(() -> {
            left = 1;
            new Till(1).toString();
        }, "first").start();
        // Orders nothing, but the first thread is done by then.
        Thread.sleep(100);
        new Thread(() -> left = 2, "second").start();
    }
}
