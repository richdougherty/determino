package nz.rd.determino.interp.sched;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sleep sets, for a depth-first search by scripts. Where a search has already tried step a at some point and now
 * tries step b there instead, a need not be tried again after b for as long as nothing that depends on a has
 * happened: that order gives the same run as a-then-b, which was tried. So a sleeps until a dependent step is taken,
 * and a run in which every step that could be taken is asleep is one already seen.
 *
 * <p>Two steps are independent if neither touches a place the other writes. The memory may add that all stores are
 * ordered with each other (a memory that gives each write a place in one list), and a pending store's arrival depends
 * on every step of its own thread.
 */
public final class Sleep {
    /** What a step touches. {@code all}: not known, so it depends on everything. */
    public record Footprint(boolean all, List<long[]> places, int thread, boolean arrival) {
        public static final Footprint NOTHING = new Footprint(false, List.of(), -1, false);
        /** A thread reaches an access that its processor will finish later, as a step of the memory's: nothing is touched yet. */
        public static final Footprint REACHES = new Footprint(false, List.of(), -1, false);
        public static final Footprint ALL = new Footprint(true, List.of(), -1, false);

        public static Footprint of(long holder, int index, boolean write) {
            return new Footprint(false, List.of(new long[] {holder, index, write ? 1 : 0}), -1, false);
        }

        public Footprint and(long holder, int index, boolean write) {
            List<long[]> p = new ArrayList<>(places);
            p.add(new long[] {holder, index, write ? 1 : 0});
            return new Footprint(all, p, thread, arrival);
        }

        public Footprint by(int thread, boolean arrival) {
            return new Footprint(all, places, thread, arrival);
        }

        public boolean touches(long holder, int index) {
            for (long[] p : places) {
                if (p[0] == holder && p[1] == index) {
                    return true;
                }
            }
            return false;
        }

        public boolean writes() {
            for (long[] p : places) {
                if (p[2] == 1) {
                    return true;
                }
            }
            return false;
        }
    }

    /** The run met a point where every step that could be taken was asleep: it is a run already seen. */
    public static final class Redundant extends RuntimeException {
        public Redundant() {
            super(null, null, false, false);
        }
    }

    private final boolean storesOrdered;
    private Map<Long, Footprint> asleep = new LinkedHashMap<>();

    public Sleep(boolean storesOrdered) {
        this.storesOrdered = storesOrdered;
    }

    public java.util.Set<Long> asleepActors() {
        return asleep.keySet();
    }

    public boolean asleep(long actor) {
        return asleep.containsKey(actor);
    }

    /** {@code chosen} is taken; the actors before it in {@code awake} were tried here before, and sleep from now. */
    public void chose(List<Long> awake, List<Footprint> footprints, int chosen) {
        Footprint c = footprints.get(chosen);
        Map<Long, Footprint> next = new LinkedHashMap<>();
        for (Map.Entry<Long, Footprint> e : asleep.entrySet()) {
            if (independent(e.getValue(), c)) {
                next.put(e.getKey(), e.getValue());
            }
        }
        for (int i = 0; i < chosen; i++) {
            if (independent(footprints.get(i), c)) {
                next.put(awake.get(i), footprints.get(i));
            }
        }
        asleep = next;
    }

    private boolean independent(Footprint a, Footprint b) {
        if (a.all || b.all) {
            return false;
        }
        if (a.thread == b.thread && (a.arrival || b.arrival)) {
            return false;
        }
        if (storesOrdered && a.writes() && b.writes()) {
            return false;
        }
        for (long[] p : a.places) {
            for (long[] q : b.places) {
                if (p[0] == q[0] && p[1] == q[1] && (p[2] == 1 || q[2] == 1)) {
                    return false;
                }
            }
        }
        return true;
    }
}
