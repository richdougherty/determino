/** What another thread sees of one whose wait an interrupt ends. */
public class GivesUp {
    static final Object lock = new Object();

    public static void main(String[] args) {
        Thread waits = new Thread(() -> {
            synchronized (lock) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    System.out.println("threw");
                }
            }
        });
        new Thread(() -> {
            waits.interrupt();
            Thread.State state = waits.getState();
            System.out.println(state + " " + waits.isInterrupted());
        }).start();
        waits.start();
    }
}
