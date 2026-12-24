package examples.nodes;

import nz.rd.determino.Guest;

/** Processes with virtual threads: one whose virtual thread pins its carrier for a second, one that starts another. */
public final class Carriers {
    private Carriers() {}

    public static void serve(String mode) throws Exception {
        if (mode.equals("pins")) {
            Object lock = new Object();
            Thread.ofVirtual()
                    .start(() -> {
                        synchronized (lock) {
                            Guest.send("harness", "pinned");
                            try {
                                Thread.sleep(1000);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    })
                    .join();
        } else {
            long start = System.nanoTime();
            Thread.ofVirtual().start(() -> {}).join();
            Guest.send("harness", "ran after " + (System.nanoTime() - start) / 1_000_000 + " ms");
        }
    }
}
