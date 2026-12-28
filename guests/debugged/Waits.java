/** Two threads, each with a lock that the other wants. With an argument, one that never comes to an end. */
public class Waits {
    static final Object A = new Object(), B = new Object();
    static volatile int ready;

    static void takes(Object first, Object second) {
        synchronized (first) {
            ready++;
            while (ready < 2) Thread.onSpinWait();
            synchronized (second) {
                System.out.println("not reached");
            }
        }
    }

    public static void main(String[] args) {
        while (args.length > 0) ready++;
        new Thread(() -> takes(A, B), "one").start();
        takes(B, A);
    }
}
