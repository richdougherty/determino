package examples.threads;

import java.io.InputStream;
import java.util.concurrent.Callable;

/** One thread asks another, or the process, for what a third changes. */
public final class ThreadAsks {
    private ThreadAsks() {}

    static volatile int x;

    /** What {@code asked} gives, after x is read, as another thread writes x and then makes the change. */
    private static String against(Runnable change, Callable<Object> asked) throws Exception {
        x = 0;
        Thread t = new Thread(() -> {
            x = 1;
            change.run();
        });
        t.start();
        String got = x + " " + asked.call();
        t.join();
        return got;
    }

    public static String run(String what) throws Exception {
        Thread of = new Thread(() -> {}, "before");
        InputStream in = InputStream.nullInputStream();
        return switch (what) {
            case "name" -> against(() -> of.setName("after"), of::getName);
            case "toString" -> against(() -> of.setName("after"), () -> of.toString().contains("after"));
            case "priority" -> against(() -> of.setPriority(7), of::getPriority);
            case "loader" -> against(() -> of.setContextClassLoader(null), () -> of.getContextClassLoader() == null);
            case "daemon" -> against(() -> of.setDaemon(true), of::isDaemon);
            case "stack" -> stack();
            case "System.in" -> against(() -> System.setIn(in), () -> System.in == in);
            default -> throw new IllegalArgumentException(what);
        };
    }

    private static void inside() {
        x = 2;
        x = 3;
    }

    /** Where another thread is, asked after what it has written is read. */
    private static String stack() throws InterruptedException {
        x = 0;
        Thread t = new Thread(() -> {
            x = 1;
            inside();
        });
        t.start();
        int read = x;
        boolean in = false;
        for (StackTraceElement e : t.getStackTrace()) {
            in |= e.getMethodName().equals("inside");
        }
        t.join();
        return read + " " + in;
    }
}
