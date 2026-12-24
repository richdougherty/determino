package examples.spin;

/** A spin that gives up after a few tries, as a spin-then-park lock does, and another thread. */
public class SpinTime {
    static volatile boolean ready;
    static volatile int other;

    public static void main(String[] args) throws InterruptedException {
        Thread t = new Thread(() -> other = 1);
        t.start();
        long start = System.nanoTime();
        for (int i = 0; i < 3 && !ready; i++) {
            Thread.onSpinWait();
        }
        System.out.println("spun for " + (System.nanoTime() - start));
        t.join();
    }
}
