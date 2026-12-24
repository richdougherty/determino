package examples;

import java.util.Arrays;
import java.util.stream.Collectors;

/** main reads where another thread is stopped (Thread.getStackTrace of another thread). */
public class OtherStacks {
    static volatile boolean inside;

    static void waitHere() throws InterruptedException {
        inside = true;
        Thread.sleep(10_000);
    }

    public static String run() throws InterruptedException {
        Thread b = new Thread(() -> {
            try {
                waitHere();
            } catch (InterruptedException e) {
                // ends
            }
        }, "B");
        b.start();
        while (!inside) {
            Thread.sleep(1);
        }
        String where = Arrays.stream(b.getStackTrace()).limit(3)
                .map(e -> e.getClassName().replaceAll(".*\\.", "") + "." + e.getMethodName())
                .collect(Collectors.joining(" < "));
        b.interrupt();
        b.join();
        return where + " | ended: " + b.getStackTrace().length;
    }
}
