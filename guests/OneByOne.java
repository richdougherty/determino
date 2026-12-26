/** Two threads wait, all are notified, and one of the two is interrupted. */
public class OneByOne {
    static final Object lock = new Object();

    static Thread waits(String name) {
        Thread t = new Thread(() -> {
            synchronized (lock) {
                try {
                    lock.wait();
                    System.out.println(name + " went on");
                } catch (InterruptedException e) {
                    System.out.println(name + " threw");
                }
            }
        });
        t.start();
        return t;
    }

    public static void main(String[] args) {
        Thread first = waits("first");
        Thread second = waits("second");
        new Thread(() -> {
            System.out.println("first is " + first.getState());
            second.interrupt();
        }).start();
        synchronized (lock) {
            lock.notifyAll();
        }
    }
}
