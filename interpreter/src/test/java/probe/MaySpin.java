package probe;

/**
 * Two threads each wait, awake, for a flag; a third sets both flags only if it reads x before a fourth writes it.
 * Where it reads 1, the two go round for ever and no order of steps ends the program.
 */
public class MaySpin {
    static volatile boolean a, b;
    static volatile int x;

    public static Object run() throws InterruptedException {
        Thread s = new Thread(() -> { while (!a) { } });
        Thread t = new Thread(() -> { while (!b) { } });
        Thread u = new Thread(() -> { if (x == 0) { a = true; b = true; } });
        Thread v = new Thread(() -> x = 1);
        s.start();
        t.start();
        u.start();
        v.start();
        s.join();
        t.join();
        return "ended";
    }
}
