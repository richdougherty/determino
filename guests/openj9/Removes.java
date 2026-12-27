import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;

/** Two threads wait in one queue, and one reference comes. */
public class Removes {
    static final Object held = new Object();
    static final ReferenceQueue<Object> queue = new ReferenceQueue<>();
    static int got;
    static int none;

    static synchronized void got(Object o) {
        if (o == null) {
            none++;
        } else {
            got++;
        }
    }

    static Thread waits() throws Exception {
        var t = new Thread(() -> {
            try {
                got(queue.remove());
            } catch (InterruptedException e) {
                // It waited until the end.
            }
        });
        t.start();
        while (t.getState() != Thread.State.WAITING) {
            Thread.sleep(1);
        }
        return t;
    }

    public static void main(String[] args) throws Exception {
        Thread a = waits();
        Thread b = waits();
        new WeakReference<>(held, queue).enqueue();
        a.join(300);
        b.join(300);
        a.interrupt();
        b.interrupt();
        a.join();
        b.join();
        System.out.println("a reference: " + got + ", nothing: " + none);
    }
}
