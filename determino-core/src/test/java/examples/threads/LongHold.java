package examples.threads;

/** One thread holds a monitor for a long (real) time, sleeping in small steps; another waits for it. */
public class LongHold {
    static final Object LOCK = new Object();

    static void holdAndWork() throws InterruptedException {
        holdAndWork(20_000_000); // long enough in real time for several of the host's 50 ms polls
    }

    static void holdAndWork(int sleeps) throws InterruptedException {
        synchronized (LOCK) {
            for (int i = 0; i < sleeps; i++) Thread.sleep(1);
        }
    }

    static void waitForIt() {
        synchronized (LOCK) {
            System.out.println("got it");
        }
    }

    public static void main(String[] args) throws Exception {
        run(20_000_000);
    }

    /** The same with a hold of {@code sleeps} sleeps of 1 ms (each takes longer to run than a plain step). */
    public static void run(int sleeps) throws Exception {
        Thread holder = new Thread(() -> {
            try {
                holdAndWork(sleeps);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }, "holder");
        holder.start();
        Thread.sleep(5);
        Thread waiter = new Thread(LongHold::waitForIt, "waiter");
        waiter.start();
        holder.join();
        waiter.join();
    }
}
