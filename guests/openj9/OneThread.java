import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.CountDownLatch;

/** One thread for references and finalizers, or two: what a finalizer that waits holds up, and what a queue gives first. */
public class OneThread {
    static final CountDownLatch runs = new CountDownLatch(1);
    static final CountDownLatch mayEnd = new CountDownLatch(1);

    static class Waits {
        @Override
        @SuppressWarnings("removal")
        protected void finalize() throws Throwable {
            System.out.println("finalized by " + Thread.currentThread().getName());
            runs.countDown();
            mayEnd.await();
        }
    }

    static Reference<?> taken;

    static WeakReference<Object> let(Object o, ReferenceQueue<Object> queue) {
        return new WeakReference<>(o, queue);
    }

    static void makes() {
        new Waits();
    }

    public static void main(String[] args) throws Exception {
        var queue = new ReferenceQueue<Object>();
        Object held = new Object();
        var all = new WeakReference<?>[] {let(held, queue), let(held, queue), let(held, queue)};
        for (var r : all) {
            r.enqueue();
        }
        var order = new StringBuilder("out of the queue:");
        for (Reference<?> r; (r = queue.poll()) != null; ) {
            order.append(' ').append(java.util.List.of(all).indexOf(r));
        }
        System.out.println(order);

        makes();
        System.gc();
        runs.await();
        var gone = let(new Object(), queue);
        System.gc();
        System.out.println("cleared " + (gone.get() == null));
        System.out.println("queued while a finalizer waits " + ((taken = queue.remove(300)) != null));
        mayEnd.countDown();
        while (taken != gone) {
            taken = queue.remove();
        }
        System.out.println("queued");
    }
}
