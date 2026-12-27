/** Buffers, with a call of a native method between each thread's store and its load. */
public class Yields {
    static int x, y, a, b;

    public static void main(String[] args) throws InterruptedException {
        Thread s = new Thread(() -> {
            // The first call loads classes, and what the kernel does for that empties the buffer too.
            Thread.yield();
            x = 1;
            Thread.yield();
            a = y;
        });
        Thread t = new Thread(() -> {
            y = 1;
            Thread.currentThread();
            b = x;
        });
        s.start();
        t.start();
        s.join();
        t.join();
        System.out.println(a + "," + b);
    }
}
