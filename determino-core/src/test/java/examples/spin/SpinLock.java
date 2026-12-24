package examples.spin;

import java.util.concurrent.atomic.AtomicBoolean;

/** A spin lock with no hint and no back-off: a thread that finds it held tries again, and again. */
public class SpinLock {
    static final AtomicBoolean locked = new AtomicBoolean();
    static int count;

    static void increment() {
        while (!locked.compareAndSet(false, true)) {
        }
        count++;
        locked.set(false);
    }

    public static void main(String[] args) throws InterruptedException {
        Runnable twice = () -> {
            increment();
            increment();
        };
        Thread a = new Thread(twice), b = new Thread(twice);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(count);
    }
}
