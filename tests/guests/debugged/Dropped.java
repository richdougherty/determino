import java.lang.ref.WeakReference;

/** Lets go of an object, collects, and says whether it is still there. */
public class Dropped {
    static Object now;

    static void rests() {
    }

    static WeakReference<Object> made() {
        now = new byte[10];
        WeakReference<Object> made = new WeakReference<>(now);
        rests();
        now = null;
        return made;
    }

    public static void main(String[] args) {
        for (int i = 0; i < 2; i++) {
            WeakReference<Object> made = made();
            System.gc();
            System.out.println(made.get() == null ? "gone" : "there");
        }
    }
}
