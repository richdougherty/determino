package examples;

/** Two threads that use a class, initialised before they start: {@link With}, which has an initialiser, or {@link Without}. */
public class InitialisedBefore {
    public static class With {
        static volatile int x, y;
        static final Object MADE = new Object();

        static int storeThenLoad(boolean first) {
            if (first) {
                x = 1;
                return y;
            }
            y = 1;
            return x;
        }
    }

    public static class Without {
        static volatile int x, y;

        static int storeThenLoad(boolean first) {
            if (first) {
                x = 1;
                return y;
            }
            y = 1;
            return x;
        }
    }

    public static String with() throws InterruptedException {
        With.x = 0;
        int[] r = new int[2];
        Thread a = new Thread(() -> r[0] = With.storeThenLoad(true)), b = new Thread(() -> r[1] = With.storeThenLoad(false));
        a.start();
        b.start();
        a.join();
        b.join();
        return r[0] + " " + r[1];
    }

    public static String without() throws InterruptedException {
        Without.x = 0;
        int[] r = new int[2];
        Thread a = new Thread(() -> r[0] = Without.storeThenLoad(true)),
                b = new Thread(() -> r[1] = Without.storeThenLoad(false));
        a.start();
        b.start();
        a.join();
        b.join();
        return r[0] + " " + r[1];
    }
}
