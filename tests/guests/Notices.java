/** One thread waits on a monitor for what the other brings. */
public class Notices {
    static final Object monitor = new Object();
    static boolean there;

    public static void main(String[] args) throws Exception {
        Thread waiter = new Thread(() -> {
            synchronized (monitor) {
                while (!there) {
                    try {
                        monitor.wait();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
            }
        });
        Thread bringer = new Thread(() -> {
            synchronized (monitor) {
                there = true;
                monitor.notifyAll();
            }
        });
        waiter.start();
        bringer.start();
        waiter.join();
        bringer.join();
        System.out.println("there");
    }
}
