import java.util.concurrent.CountDownLatch;

/** Two threads that each have one monitor and want the other's. */
public class Embrace {
    static final Object left = new Object(), right = new Object();

    public static void main(String[] args) {
        CountDownLatch has = new CountDownLatch(1);
        Thread second = new Thread(() -> {
            synchronized (right) {
                has.countDown();
                synchronized (left) {
                    System.out.println("never");
                }
            }
        }, "right-first");
        new Thread(() -> {
            synchronized (left) {
                second.start();
                try {
                    has.await();
                } catch (InterruptedException e) {
                    return;
                }
                synchronized (right) {
                    System.out.println("never");
                }
            }
        }, "left-first").start();
    }
}
