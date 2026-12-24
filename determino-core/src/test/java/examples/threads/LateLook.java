package examples.threads;

/** One thread asks whether another has started, but only once a third has written: most runs of it never ask. */
public class LateLook {
    static volatile int asked, ran;

    public static void run() {
        Thread last = new Thread(() -> ran = 1);
        Thread looks = new Thread(() -> {
            if (asked == 1) {
                System.out.println(last.isAlive() + " " + ran);
            }
        });
        Thread asks = new Thread(() -> asked = 1);
        looks.start();
        asks.start();
        last.start();
    }
}
