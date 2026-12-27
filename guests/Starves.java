import java.util.concurrent.atomic.AtomicInteger;

/** One thread takes a lock and lets it go again and again, until another has had it once. */
public class Starves {
    static final AtomicInteger lock = new AtomicInteger();
    static volatile boolean had;

    public static void main(String[] args) throws Exception {
        Thread a = new Thread(() -> {
            while (!had) {
                if (lock.compareAndSet(0, 1)) {
                    lock.set(0);
                }
            }
        });
        Thread b = new Thread(() -> {
            while (!lock.compareAndSet(0, 1)) {
            }
            lock.set(0);
            had = true;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println("both");
    }
}
