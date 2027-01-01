import java.lang.ref.WeakReference;

/** A long takes two locals, so what was in the second one before is no reference any more. */
public class HalfOfALong {
    static long sum;

    public static void main(String[] args) {
        WeakReference<Object> w;
        {
            int a = args.length;
            Object o = new Object();
            w = new WeakReference<>(o);
            sum += a;
        }
        long x = sum + 5;
        System.gc();
        System.out.println(w.get() == null);
        System.out.println(x);
    }
}
