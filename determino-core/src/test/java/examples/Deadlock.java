package examples;

/** The classic lock-ordering deadlock. The sleeps make it happen under every schedule. */
public class Deadlock {
    private static final Object a = new Object();
    private static final Object b = new Object();

    public static void main(String[] args) throws InterruptedException {
        Thread t1 = new Thread(() -> lockBoth(a, b), "first");
        Thread t2 = new Thread(() -> lockBoth(b, a), "second");
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        System.out.println("unreachable");
    }

    private static void lockBoth(Object x, Object y) {
        synchronized (x) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            synchronized (y) {
                System.out.println("got both");
            }
        }
    }
}
