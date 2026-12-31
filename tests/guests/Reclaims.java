import java.lang.ref.Cleaner;
import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;

/** What follows a collection: a reference in its queue, a finalizer, a cleaner's action. */
public class Reclaims {
    static volatile int finalized, cleaned;

    static class Ends {
        @Override
        @SuppressWarnings("removal")
        protected void finalize() {
            finalized++;
        }
    }

    static void leaves(Cleaner cleaner) {
        new Ends();
        cleaner.register(new Object(), () -> cleaned++);
    }

    static PhantomReference<Object> follows(ReferenceQueue<Object> queue) {
        return new PhantomReference<>(new Object(), queue);
    }

    @SuppressWarnings("removal")
    public static void main(String[] args) throws Exception {
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        PhantomReference<Object> r = follows(queue);
        leaves(Cleaner.create());
        System.gc();
        System.out.println("in its queue: " + (queue.remove(10_000) == r));
        System.runFinalization();
        for (int i = 0; i < 1000 && finalized + cleaned < 2; i++) {
            Thread.sleep(10);
        }
        System.out.println("finalized " + finalized + ", cleaned " + cleaned);
    }
}
