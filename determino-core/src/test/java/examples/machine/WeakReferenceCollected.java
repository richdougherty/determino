package examples.machine;
import java.lang.ref.WeakReference;
public class WeakReferenceCollected {
    static WeakReference<Object> weak;
    public static void main(String[] a) throws Exception {
        weak = new WeakReference<>(new Object());
        System.gc();
        System.out.println("cleared=" + (weak.get() == null));
    }
}
