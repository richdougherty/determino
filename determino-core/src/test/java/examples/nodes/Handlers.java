package examples.nodes;

import nz.rd.determino.Guest;

/** A process that sets its JVM's default handler, and one that doesn't: each has a thread that throws. */
public final class Handlers {
    private Handlers() {}

    public static void serve(String mode) throws Exception {
        if (mode.equals("sets")) {
            Thread.setDefaultUncaughtExceptionHandler((t, e) -> Guest.send("harness", "handled " + e.getMessage()));
        }
        Thread t = new Thread(() -> {
            throw new IllegalStateException("of " + mode);
        });
        t.start();
        t.join();
        Guest.send("harness", mode + ": " + t.getName() + ", handler " + (Thread.getDefaultUncaughtExceptionHandler() != null));
    }
}
