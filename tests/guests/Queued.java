import java.lang.ref.Cleaner;
import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;

/** How long a collection that is asked for takes, and what becomes of references by it. */
public class Queued {
    public static void main(String[] a) throws Exception {
        long from = System.nanoTime();
        System.gc();
        System.out.println("at once: " + (System.nanoTime() - from < 900_000_000));
        var queue = new ReferenceQueue<Object>();
        var weak = new WeakReference<Object>(new Object(), queue);
        var phantom = new PhantomReference<Object>(new Object(), queue);
        boolean[] cleaned = {false};
        Cleaner.create().register(new Object(), () -> cleaned[0] = true);
        System.gc();
        Thread.sleep(500);
        System.out.println("cleared: " + (weak.get() == null));
        System.out.println("in the queue: " + (queue.poll() != null) + " " + (queue.poll() != null));
        System.out.println("cleaned: " + cleaned[0]);
    }
}
