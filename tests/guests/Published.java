/** A new object is a lock that others find in a static field at once. */
public class Published {
    static volatile Object lock;
    static int x, y;

    static void both() {
        Object o = new Object();
        lock = o;
        synchronized (o) {
            x++;
            y++;
        }
    }

    public static void main(String[] args) throws Exception {
        both();
        lock = null;
        System.out.println("compile it");
        Thread a = new Thread(Published::both), b = new Thread(() -> {
            Object o;
            while ((o = lock) == null) Thread.onSpinWait();
            synchronized (o) {
                System.out.println(x == y);
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
    }
}
