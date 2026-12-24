package nz.rd.determino.internal.jdk;

import java.util.Map;
import java.util.Set;

/**
 * The host's {@code Set.of} and {@code Map.of}, handed to the run by JDK code: they iterate in an order salted when
 * the host JVM starts, so where one crosses into the run it is re-ordered by the run's hashes ({@link #sort}). The
 * run's own are its copies of java.util's, which iterate in an order from the run.
 */
public final class Immutables {
    private Immutables() {}

    // ---- the host's own Set.of / Map.of, handed to the guest by JDK code ----

    private static final Class<?> SET12 = Set.of(1, 2).getClass();
    private static final Class<?> SETN = Set.of(1, 2, 3).getClass();
    private static final Class<?> MAPN = Map.of(1, 1, 2, 2).getClass();

    /**
     * Whether {@code o} is one of the host JDK's salted immutable sets or maps with more than one
     * element (with fewer, there is no order to vary).
     */
    public static boolean salted(Object o) {
        Class<?> c = o.getClass();
        return (c == SET12 || c == SETN) && ((Set<?>) o).size() > 1 || c == MAPN && ((Map<?, ?>) o).size() > 1;
    }

    /** {@code a} in an order fixed by its elements and {@code hash}, whatever order it came in. */
    public static void sort(Object[] a, java.util.function.ToIntFunction<Object> hash) {
        sort(a, 0, hash);
    }

    private static void sort(Object[] a, long seed, java.util.function.ToIntFunction<Object> hash) {
        long[] keys = new long[a.length];
        Integer[] index = new Integer[a.length];
        for (int i = 0; i < a.length; i++) {
            keys[i] = mix(seed ^ hash.applyAsInt(a[i]));
            index[i] = i;
        }
        java.util.Arrays.sort(index, (x, y) -> {
            int c = Long.compare(keys[x], keys[y]);
            if (c == 0) {
                c = a[x].getClass().getName().compareTo(a[y].getClass().getName());
            }
            if (c == 0) {
                c = tieBreak(a[x]).compareTo(tieBreak(a[y]));
            }
            return c;
        });
        Object[] sorted = new Object[a.length];
        for (int i = 0; i < a.length; i++) {
            sorted[i] = a[index[i]];
        }
        System.arraycopy(sorted, 0, a, 0, a.length);
    }

    /** A string for the rare equal hashes; only for values whose string form is their content. */
    private static String tieBreak(Object o) {
        return o instanceof CharSequence
                        || o instanceof Number
                        || o instanceof Enum<?>
                        || o instanceof Character
                        || o instanceof Boolean
                        || o instanceof Class<?>
                ? String.valueOf(o)
                : "";
    }

    private static long mix(long z) { // SplitMix64's finaliser
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
