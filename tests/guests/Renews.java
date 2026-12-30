import java.lang.ref.WeakReference;

/** Makes one million bytes of short-lived arrays, and counts how often a weakly held object is gone by then. */
public class Renews {
    public static void main(String[] args) {
        WeakReference<Object> held = new WeakReference<>(new Object());
        int renewed = 0;
        for (int i = 0; i < 100; i++) {
            byte[] page = new byte[10_000];
            page[i] = 1;
            if (held.get() == null) {
                held = new WeakReference<>(new Object());
                renewed++;
            }
        }
        System.out.println("renewed " + renewed + " times");
    }
}
