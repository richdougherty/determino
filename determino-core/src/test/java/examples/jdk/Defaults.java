package examples.jdk;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.Locale;

/** One thread sets a default of the JVM's, which the other uses without asking for it. */
public final class Defaults {
    private Defaults() {}

    private static String got = "";

    public static String locale() throws InterruptedException {
        Thread other = new Thread(() -> got = String.format("%.1f", 1.5));
        other.start();
        Locale.setDefault(Locale.FRANCE);
        other.join();
        return got;
    }

    public static String out() throws InterruptedException {
        Thread other = new Thread(() -> System.out.print("printed"));
        other.start();
        System.setOut(new PrintStream(new OutputStream() {
            @Override
            public void write(int b) {
                got = "kept";
            }
        }));
        other.join();
        return got;
    }
}
