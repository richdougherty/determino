/** One thread owns a monitor twice and sleeps, another is blocked entering it, and a third waits on another monitor. */
public class MonitorUse {
    static final Object owned = new Object(), waited = new Object();

    public static void main(String[] args) throws Exception {
        Thread waiter = new Thread(() -> {
            synchronized (waited) {
                try {
                    waited.wait();
                } catch (InterruptedException e) {
                    System.out.println("interrupted");
                }
            }
        }, "waiter");
        Thread enters = new Thread(() -> {
            synchronized (owned) {
                waiter.interrupt();
            }
        }, "enters");
        synchronized (owned) {
            synchronized (owned) {
                waiter.start();
                enters.start();
                Thread.sleep(1000);
            }
        }
    }
}
