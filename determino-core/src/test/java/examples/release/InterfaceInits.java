package examples.release;

/** Static initialisers of interfaces, which the JVM runs whole: what one writes is written at the use that starts it. */
public class InterfaceInits {
    private static int x;
    private static int seen;

    private static int write(int value) {
        x = value;
        return value;
    }

    interface Called {
        int V = write(1);

        static int v() {
            return 0;
        }
    }

    interface Read {
        int V = write(1);
    }

    interface Inherited {
        int V = write(1);

        default int v() {
            return 0;
        }
    }

    private static final class Inheriting implements Inherited {}

    private static String against(Runnable use) throws InterruptedException {
        Thread t = new Thread(use);
        Thread u = new Thread(() -> seen = x);
        t.start();
        u.start();
        t.join();
        u.join();
        return seen + " " + x;
    }

    public static String called() throws InterruptedException {
        return against(Called::v);
    }

    public static String calledDirectly() throws InterruptedException {
        return against(() -> Called.v());
    }

    public static String read() throws InterruptedException {
        return against(() -> {
            int v = Read.V;
        });
    }

    public static String inherited() throws InterruptedException {
        return against(() -> new Inheriting().v());
    }
}
