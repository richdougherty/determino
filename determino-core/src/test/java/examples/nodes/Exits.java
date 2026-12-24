package examples.nodes;

import nz.rd.determino.Guest;

/** A process that calls System.exit, on its main thread, a daemon or another, with a shutdown hook or none; and one that goes on. */
public final class Exits {
    /** With no value given, so this class has no static initialiser: the harness may look at it all the same. */
    private static volatile int ticks;

    private Exits() {}

    public static void serve(String thread, boolean hook) throws InterruptedException {
        String before = Guest.diskRead("lives");
        int life = before == null ? 1 : Integer.parseInt(before) + 1;
        Guest.diskWrite("lives", String.valueOf(life));
        if (hook) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook of life " + life)));
        }
        if (thread.equals("main")) {
            System.exit(1);
        }
        Thread t = new Thread(() -> System.exit(1));
        t.setDaemon(thread.equals("daemon"));
        t.start();
        Thread.sleep(3_600_000); // The exit ends this thread too.
    }

    /** Counts seconds, at 0.5 s, 1.5 s and so on. */
    public static void ticks() throws InterruptedException {
        Thread.sleep(500);
        while (true) {
            ticks++;
            Thread.sleep(1_000);
        }
    }
}
