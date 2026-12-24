package examples.memory;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

/** Two threads that meet in an array, or an object, only through the JDK's own code. */
public class Handed {
    private static String two(Runnable write, Supplier<Object> read) throws InterruptedException {
        Object[] seen = new Object[1];
        Thread w = new Thread(write), r = new Thread(() -> seen[0] = read.get());
        w.start();
        r.start();
        w.join();
        r.join();
        return "" + seen[0];
    }

    public static String fill() throws InterruptedException {
        int[] a = new int[2];
        return two(() -> Arrays.fill(a, 1), () -> a[0]);
    }

    public static String sort() throws InterruptedException {
        int[] a = {1, 0};
        return two(() -> Arrays.sort(a, 0, 2), () -> a[1]);
    }

    public static String toArray() throws InterruptedException {
        Integer[] a = {0};
        List<Integer> one = List.of(1);
        return two(() -> one.toArray(a), () -> a[0]);
    }

    public static String getChars() throws InterruptedException {
        char[] a = {'0'};
        return two(() -> "1".getChars(0, 1, a, 0), () -> a[0]);
    }

    /** Both ends unseen. */
    public static String fillAndHash() throws InterruptedException {
        long[] a = {0};
        return two(() -> Arrays.fill(a, 1), () -> Arrays.hashCode(a) - 31);
    }

    /** More elements than a step names. */
    public static String fillMany() throws InterruptedException {
        byte[] a = new byte[1000];
        return two(() -> Arrays.fill(a, (byte) 1), () -> a[999]);
    }

    static class Pair implements Cloneable {
        int left;

        Pair copy() {
            try {
                return (Pair) super.clone();
            } catch (CloneNotSupportedException e) {
                throw new AssertionError(e);
            }
        }
    }

    public static String superClone() throws InterruptedException {
        Pair p = new Pair();
        return two(() -> p.left = 1, () -> p.copy().left);
    }

    public static String asListSet() throws InterruptedException {
        Integer[] a = {0};
        List<Integer> view = Arrays.asList(a);
        return two(() -> view.set(0, 1), () -> a[0]);
    }

    public static String cleared() throws InterruptedException {
        WeakReference<Object> ref = new WeakReference<>("kept");
        return two(ref::clear, () -> ref.get() == null ? 1 : 0);
    }

    public static String collected() throws InterruptedException {
        WeakReference<Object> ref = new WeakReference<>(new Object());
        return two(System::gc, () -> ref.get() == null ? 1 : 0);
    }

    public static String builder() throws InterruptedException {
        StringBuilder a = new StringBuilder();
        return two(() -> a.append(1), a::length);
    }

    public static String varargs() {
        return String.format("%s%s", "a", "b");
    }

    public static int ownArray() {
        return List.of(1, 1).toArray(Integer[]::new).length;
    }

    public static int sharedArray() {
        Integer[] a = new Integer[2];
        return List.of(1, 1).toArray(n -> a).length;
    }
}
