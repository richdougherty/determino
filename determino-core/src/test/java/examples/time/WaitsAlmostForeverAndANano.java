package examples.time;

/**
 * Waits with the longest timeouts there are and a nanosecond more: {@code sleep}, {@code wait} and {@code join} round
 * the part of a millisecond up, which must not take the longest timeout past the end of the clock. Each wait should
 * end only when what it waits for happens.
 */
public class WaitsAlmostForeverAndANano {
    static final Object lock = new Object();
    static boolean ready;

    public static void main(String[] args) throws InterruptedException {
        Thread main = Thread.currentThread();
        Thread t = new Thread(() -> {
            Thread.yield();
            main.interrupt();
            Thread.yield();
            synchronized (lock) {
                ready = true;
                lock.notifyAll();
            }
            Thread.yield();
        });
        t.start();
        boolean interrupted = false;
        try {
            Thread.sleep(Long.MAX_VALUE, 1);
        } catch (InterruptedException e) {
            interrupted = true;
        }
        System.out.println("slept: interrupted " + interrupted);
        synchronized (lock) {
            while (!ready) {
                lock.wait(Long.MAX_VALUE, 1);
            }
            System.out.println("waited: ready " + ready);
        }
        t.join(Long.MAX_VALUE, 1);
        System.out.println("joined: alive " + t.isAlive());
    }
}
