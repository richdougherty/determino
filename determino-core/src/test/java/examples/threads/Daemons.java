package examples.threads;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

/** What a daemon does before the program ends, and an exception nobody sees printed. */
public final class Daemons {
    private Daemons() {}

    static int a;
    static int b;
    static volatile int y;

    /** The daemon fails once B has gone, if A keeps the program going for long enough. */
    public static void failsWhenBHasGone() {
        Thread first = new Thread(() -> a = 1, "A");
        Thread second = new Thread(() -> b = 1, "B");
        Thread daemon = new Thread(
                () -> {
                    try {
                        second.join();
                    } catch (InterruptedException e) {
                        return;
                    }
                    throw new IllegalStateException("B has gone");
                },
                "D");
        daemon.setDaemon(true);
        first.start();
        second.start();
        daemon.start();
    }

    /** A thread that may fail, in a program that has sent System.err elsewhere. */
    public static void failsUnseen() throws InterruptedException {
        System.setErr(new PrintStream(new ByteArrayOutputStream()));
        Thread reader = new Thread(
                () -> {
                    if (y == 0) {
                        throw new IllegalStateException("saw 0");
                    }
                },
                "R");
        Thread writer = new Thread(() -> y = 1, "W");
        writer.start();
        reader.start();
        writer.join();
        reader.join();
    }
}
