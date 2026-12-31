import java.lang.ref.Cleaner;
import java.lang.ref.WeakReference;

/** For -XX:-CompactStrings and --finalization=disabled: a String takes two bytes for each letter, and no finalizer runs. */
public class Uncompact {
    static volatile boolean finalized;

    static class Old {
        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {
            finalized = true;
        }
    }

    public static void main(String[] a) throws Exception {
        var coder = String.class.getDeclaredMethod("coder");
        coder.setAccessible(true);
        for (String s : new String[] {"abc", "a" + a.length, new String(new char[] {'x'}), "\u0416", String.valueOf(1.5)}) {
            System.out.println(s.length() + " " + coder.invoke(s) + " " + s.equals(new String(s.toCharArray())) + " " + s.hashCode());
        }
        var sb = new StringBuilder("ab").append('c').append(12).reverse();
        System.out.println(sb + " " + sb.indexOf("cb") + " " + "ABC".toLowerCase() + " " + "a,b,c".split(",").length);
        var gone = new WeakReference<Object>(new Old());
        var cleaned = new java.util.concurrent.CountDownLatch(1);
        Cleaner.create().register(new Object(), cleaned::countDown);
        while (gone.get() != null || cleaned.getCount() > 0) {
            System.gc();
            Thread.sleep(10);
        }
        Thread.sleep(100);
        System.out.println("finalized " + finalized);
    }
}
