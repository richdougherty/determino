package examples;

/**
 * A constant that only one class stores, and that class is loaded in some runs only: {@code Writer} stores 7 to
 * {@code x}, and the second thread calls it only if it sees {@code go}. Under load buffering the main thread's read of
 * {@code x} may be promised 7, but only in a run that has loaded {@code Writer}.
 */
public final class LoadBufferingClasses {
    private LoadBufferingClasses() {}

    static int x;
    static int go;

    static final class Writer {
        static void write() {
            x = 7;
        }
    }

    public static String main() throws InterruptedException {
        Thread t = new Thread(() -> {
            if (go == 1) {
                Writer.write();
            }
        });
        t.start();
        go = 1;
        int r = x;
        t.join();
        return String.valueOf(r);
    }
}
