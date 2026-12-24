package examples.nodes;

/** A process whose main starts a worker and a daemon and ends: whether it is up is a race with the one who asks. */
public final class EndsAsItIsAskedFor {
    private EndsAsItIsAskedFor() {}

    public static void serve(boolean worker) {
        Thread daemon = new Thread(() -> System.out.println("daemon"));
        daemon.setDaemon(true);
        daemon.start();
        if (worker) {
            new Thread(() -> System.out.println("worker")).start();
        }
    }
}
