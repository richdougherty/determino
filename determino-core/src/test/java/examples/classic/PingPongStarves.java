package examples.classic;

/**
 * Two threads hand a turn back and forth (wait/notify: neither spins, neither runs long) until a third sets a flag.
 * Under fixed priorities, with the third below both, it never runs; a real OS gets to it at once. ZooKeeper's leader
 * election does this between a looking voter and an observer (each answers the other), which kept a determino run
 * stuck for good. Gives up after 100,000 rounds, as "starved".
 */
public final class PingPongStarves {
    private static final Object LOCK = new Object();
    private static int turn;
    private static volatile boolean stop;
    private static volatile boolean starved;

    public static String scenario() throws InterruptedException {
        turn = 0;
        stop = false;
        starved = false;
        Thread[] players = new Thread[2];
        for (int p = 0; p < 2; p++) {
            int me = p;
            players[p] = new Thread(() -> {
                for (int round = 0; round < 100_000 && !stop; round++) {
                    synchronized (LOCK) {
                        while (turn != me && !stop) {
                            try {
                                LOCK.wait();
                            } catch (InterruptedException e) {
                                return;
                            }
                        }
                        turn = 1 - me;
                        LOCK.notifyAll();
                    }
                }
                if (!stop) starved = true;
                synchronized (LOCK) {
                    stop = true;
                    LOCK.notifyAll();
                }
            }, "player" + p);
        }
        Thread setter = new Thread(() -> stop = true, "setter");
        players[0].start();
        players[1].start();
        setter.start();
        for (Thread t : players) t.join();
        setter.join();
        return starved ? "starved" : "done";
    }
}
