import java.lang.ref.WeakReference;

/** Asks a weak reference twice: in between, its object can go. */
public class Twice {
    static int asked;

    static WeakReference<StringBuilder> made() {
        return new WeakReference<>(new StringBuilder("there"));
    }

    public static void main(String[] args) {
        WeakReference<StringBuilder> r = made();
        asked = 0;
        if (r.get() != null) {
            asked = 1;
            try {
                System.out.println(r.get().toString());
            } catch (NullPointerException e) {
                System.out.println("gone");
            }
        }
    }
}
