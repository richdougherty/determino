/** A thread waits, and is interrupted. */
public class Interrupted {
    static String how = "";

    public static void main(String[] args) throws Exception {
        Object monitor = new Object();
        Thread waiter = new Thread(() -> {
            synchronized (monitor) {
                try {
                    monitor.wait();
                    how = "woken";
                } catch (InterruptedException e) {
                    how = "interrupted";
                }
            }
        });
        Thread other = new Thread(waiter::interrupt);
        waiter.start();
        other.start();
        waiter.join();
        other.join();
        System.out.println(how);
    }
}
