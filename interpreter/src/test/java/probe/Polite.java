package probe;

/**
 * Two threads, each saying "mine", looking whether the other says so, and taking it back: a loop that writes on every
 * turn. Each can end when it finds the other not saying so; both may also go on for as long as the turns fall badly
 */
public class Polite {
    static volatile boolean a, b;

    public static Object run() throws InterruptedException {
        Thread s = new Thread(() -> {
            boolean free = false;
            while (!free) {
                a = true;
                free = !b;
                a = false;
            }
        });
        Thread t = new Thread(() -> {
            boolean free = false;
            while (!free) {
                b = true;
                free = !a;
                b = false;
            }
        });
        s.start();
        t.start();
        s.join();
        t.join();
        return "ended";
    }
}
