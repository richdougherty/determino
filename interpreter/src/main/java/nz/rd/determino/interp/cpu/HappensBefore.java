package nz.rd.determino.interp.cpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Which accesses of a run Java puts in no order (JLS 17.4.5): two by different threads to one place, one a write, both
 * plain, and neither before the other by a volatile, a lock, a start or a join. {@link Sequential} shows such a
 * program one order at a time; a real JVM may show it more. This says where that is so, and changes nothing.
 *
 * <p>A clock for each thread, and one for each place that orders. Every access that isn't plain both takes and hands on, also where
 * Java would have only one of the two, and nothing is kept from one run to the next: so it finds such places in runs that show them, and
 * never says that there are none.
 */
public final class HappensBefore {
    public enum Plain {
        /** To be looked at. */
        ASKED,
        /** Of code that hands things over by plain accesses between fences, and knows what it does: it orders, as if it were volatile. */
        ORDERS,
        NOTHING
    }

    /** Told by the machine, which knows whose code it is. */
    public interface Asker {
        /** What a plain access is. */
        Plain is(int thread, Loc loc);

        void unordered(int thread, Loc loc);
    }

    /** By thread: when each last read the place and last wrote it, on its own clock. */
    private static final class Seen {
        int[] reads = {}, writes = {};
    }

    private final Asker asker;
    private final List<int[]> threads = new ArrayList<>();
    private final Map<Loc, int[]> places = new HashMap<>();
    private final Map<Loc, Seen> seen = new HashMap<>();
    /** What was handed over by other means than a place, by its stamp less one. */
    private final List<int[]> handed = new ArrayList<>();

    HappensBefore(Asker asker) {
        this.asker = asker;
    }

    private int[] clock(int thread) {
        while (threads.size() <= thread) {
            int[] c = new int[threads.size() + 1];
            c[threads.size()] = 1;
            threads.add(c);
        }
        return threads.get(thread);
    }

    private static int at(int[] c, int i) {
        return i < c.length ? c[i] : 0;
    }

    private static int[] latest(int[] a, int[] b) {
        int[] c = Arrays.copyOf(a, Math.max(a.length, b.length));
        for (int i = 0; i < b.length; i++) {
            c[i] = Math.max(c[i], b[i]);
        }
        return c;
    }

    /** A volatile access, a lock's, an atomic one. */
    void orders(int thread, Loc loc) {
        int[] c = clock(thread), of = places.get(loc);
        c = of == null ? c : latest(c, of);
        places.put(loc, c.clone());
        c[thread]++;
        threads.set(thread, c);
    }

    void plain(int thread, Loc loc, boolean write) {
        Plain is = asker.is(thread, loc);
        if (is == Plain.ORDERS && (write || places.containsKey(loc))) {
            orders(thread, loc);
        }
        if (is != Plain.ASKED) {
            return;
        }
        int[] c = clock(thread);
        Seen s = seen.computeIfAbsent(loc, x -> new Seen());
        if (after(c, s.writes, thread) || (write && after(c, s.reads, thread))) {
            asker.unordered(thread, loc);
        }
        if (write) {
            s.writes = with(s.writes, thread, c[thread]);
        } else {
            s.reads = with(s.reads, thread, c[thread]);
        }
    }

    /** Whether another thread did something that the clock doesn't come after. */
    private static boolean after(int[] clock, int[] did, int thread) {
        for (int other = 0; other < did.length; other++) {
            if (other != thread && did[other] > at(clock, other)) {
                return true;
            }
        }
        return false;
    }

    private static int[] with(int[] all, int i, int v) {
        int[] c = i < all.length ? all : Arrays.copyOf(all, i + 1);
        c[i] = v;
        return c;
    }

    long published(int thread) {
        int[] c = clock(thread);
        handed.add(c.clone());
        c[thread]++;
        return handed.size();
    }

    void observes(int thread, long stamp) {
        if (stamp > 0) {
            threads.set(thread, latest(clock(thread), handed.get((int) stamp - 1)));
        }
    }
}
