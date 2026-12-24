package examples.threads;

/** A bound method reference to a hooked JDK method on a subclass (Ratis's {@code daemon::start}). */
public class BoundStart {
    static final class Worker extends Thread {
        Worker() {
            super(() -> System.out.println("ran"), "worker");
        }
    }

    public static void main(String[] args) throws Exception {
        Worker w = new Worker();
        Runnable start = w::start;
        start.run();
        w.join();
        System.out.println("joined");
    }
}
