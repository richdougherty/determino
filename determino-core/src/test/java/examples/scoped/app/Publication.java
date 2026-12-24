package examples.scoped.app;

import examples.scoped.lib.Stats;

/**
 * The code under test: a value published by a plain flag, between two threads that each also call a library
 * ({@link Stats}). {@code "unpublished"} is the bug: the reader saw the flag and not the value, which takes the
 * writer's stores or the reader's loads going out of order.
 */
public final class Publication {
    static int value;
    static int ready;
    static int seen = -1;

    private Publication() {}

    public static String run() throws InterruptedException {
        Thread writer = new Thread(() -> {
            Stats.note(1);
            value = 42;
            ready = 1;
            Stats.note(2);
        });
        Thread reader = new Thread(() -> {
            Stats.note(3);
            if (ready == 1) {
                seen = value;
            }
            Stats.note(4);
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return seen == 0 ? "unpublished" : "ok";
    }
}
