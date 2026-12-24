package examples.nodes;

import nz.rd.determino.Guest;

/** A server with a thread, not a daemon, that ticks for as long as the process lives. */
public final class Ticks {
    private Ticks() {}

    public static void serve() {
        Thread ticks = new Thread(() -> {
            try {
                while (true) {
                    Thread.sleep(100);
                }
            } catch (InterruptedException e) {
                // Nobody interrupts it.
            }
        });
        ticks.setDaemon(false);
        ticks.start();
        Guest.send("harness", "up");
    }
}
