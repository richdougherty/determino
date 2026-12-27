/** One thread waits on a monitor that nobody ever notifies. */
public class Exits {
    static final Object monitor = new Object();
    static String seen = "nothing";

    public static void main(String[] args) throws Exception {
        Thread w = new Thread(() -> {
            synchronized (monitor) {
                try {
                    monitor.wait();
                    seen = "woke";
                } catch (InterruptedException e) {
                    seen = "threw";
                }
            }
        });
        synchronized (monitor) {
            w.start();
        }
        w.join();
        System.out.println(seen);
    }
}
