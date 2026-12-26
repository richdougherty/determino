/** One thread waits for a time, one forever, and one notifies once. */
public class Notified {
    static final Object monitor = new Object();
    static String first = "-", second = "-";

    static String waits(long time) {
        synchronized (monitor) {
            try {
                monitor.wait(time);
                return "went on" + (Thread.currentThread().isInterrupted() ? ", interrupted" : "");
            } catch (InterruptedException e) {
                return "threw";
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Thread a = new Thread(() -> first = waits(5));
        Thread b = new Thread(() -> second = waits(0));
        a.start();
        b.start();
        Thread c = new Thread(() -> {
            synchronized (monitor) {
                monitor.notify();
                a.interrupt();
            }
        });
        c.start();
        a.join();
        b.join();
        System.out.println(first + "; " + second);
    }
}
