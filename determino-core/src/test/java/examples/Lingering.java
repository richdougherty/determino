package examples;

/** The entry method returns, but a non-daemon thread ticks on for ever (as an idle scheduler thread does). */
public class Lingering {
    public static String ticker() {
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "ticker");
        t.start();
        return "main returned";
    }

    /** The same ticker, stopped after a minute: ends normally within any limit above that. */
    public static String tickerForAMinute() throws InterruptedException {
        Thread t = new Thread(() -> {
            long end = System.nanoTime() + 60_000_000_000L;
            while (System.nanoTime() < end) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "ticker");
        t.start();
        return "main returned";
    }
}
