import java.util.concurrent.CountDownLatch;

/** Each of two threads has a lock and wants the other's, in every run. */
public class Embrace {
    static final CountDownLatch both = new CountDownLatch(2);

    static void takes(Object own, Object other) {
        synchronized (own) {
            both.countDown();
            while (both.getCount() > 0) {
                Thread.yield();
            }
            synchronized (other) {
                System.out.println("never");
            }
        }
    }

    public static void main(String[] args) {
        Object a = new Object(), b = new Object();
        System.out.println("begins with " + String.join(" ", args));
        new Thread(() -> takes(a, b), "one").start();
        new Thread(() -> takes(b, a), "two").start();
    }
}
