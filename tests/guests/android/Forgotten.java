import java.lang.ref.*;

/** Waits until a collection finds what it has forgotten; it asks for none itself. */
public class Forgotten {
    static class Ends {
        protected void finalize() {
            System.out.println("ends");
        }
    }

    static ReferenceQueue<Object> queue = new ReferenceQueue<>();
    static Reference<?> forgotten;

    static void forget() {
        new Ends();
        forgotten = new WeakReference<>(new Object(), queue);
    }

    public static void main(String[] args) throws Exception {
        forget();
        System.out.println(queue.remove() == forgotten);
    }
}
