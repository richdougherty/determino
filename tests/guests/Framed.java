import java.util.concurrent.CountDownLatch;

/// Which frames there are in what the JVM tells of a trace: of an error that the class loader makes, of a lambda in a dump of
/// all threads and in a walk of the stack, and of an error that there is no memory left to make.
public class Framed {
    /// Its file isn't there when the program runs.
    static class Gone {
        static void isUsed() {}
    }

    static class Uses {
        static void use() {
            Gone.isUsed();
        }
    }

    static String of(StackTraceElement e) {
        // A number of the run's own is in the name of a lambda's class.
        return e.getClassName().replaceAll("/.*", "/") + "." + e.getMethodName() + (e.isNativeMethod() ? " native" : "");
    }

    static void show(String what, StackTraceElement[] trace) {
        System.out.println(what);
        for (StackTraceElement e : trace) {
            // JDK 21 has one more method here than 25.
            if (!e.getClassName().endsWith("AppClassLoader")) {
                System.out.println("  " + of(e));
            }
        }
    }

    static long[] fill(int depth) {
        return depth > 0 ? fill(depth - 1) : new long[Integer.MAX_VALUE];
    }

    public static void main(String[] args) throws Exception {
        try {
            Uses.use();
        } catch (NoClassDefFoundError e) {
            show(e.toString(), e.getStackTrace());
            show(e.getCause().toString(), e.getCause().getStackTrace());
        }
        try {
            Class.forName("[Lno.Such;");
        } catch (ClassNotFoundException e) {
            show(e.toString(), e.getStackTrace());
        }
        CountDownLatch waits = new CountDownLatch(1);
        Object at = new Object();
        Thread t = new Thread(() -> {
            synchronized (at) {
                try {
                    waits.countDown();
                    at.wait();
                } catch (InterruptedException e) {
                    show("walk", new StackTraceElement[0]);
                    StackWalker.getInstance(StackWalker.Option.SHOW_HIDDEN_FRAMES)
                            .forEach(f -> System.out.println("  " + of(f.toStackTraceElement())));
                }
            }
        });
        t.start();
        waits.await();
        // It waits once nobody has the monitor.
        synchronized (at) {
            show("dump", Thread.getAllStackTraces().get(t));
            show("one", t.getStackTrace());
        }
        t.interrupt();
        t.join();
        Object[] arrays = {java.lang.reflect.Array.newInstance(int.class, 2, 3)};
        System.out.println(((int[][]) arrays[0])[1].length);
        try {
            java.lang.reflect.Array.newInstance(int.class, 1, -1);
        } catch (NegativeArraySizeException e) {
            show(e.toString(), e.getStackTrace());
        }
        try {
            fill(100);
        } catch (OutOfMemoryError e) {
            System.out.println(e.getStackTrace().length + " " + of(e.getStackTrace()[0]));
        }
    }
}
