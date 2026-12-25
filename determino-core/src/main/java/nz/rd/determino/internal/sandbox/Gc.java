package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.List;

/**
 * The sandbox's garbage collector, as far as the guest can see one: which references are cleared,
 * and when. The guest's references ({@code determino.replace.java.lang.ref}) keep their referents
 * here, strongly, so the host's GC never clears them by itself. At a collection (a scheduler
 * decision), each referent the collection may clear is held only through a probe, the host GC
 * runs, and the references whose probes it cleared are cleared: exactly those whose referents
 * nothing else in the guest (or the sandbox) still reaches.
 *
 * <p>That is as deterministic as the guest's reachability. What the sandbox itself keeps of an
 * object is let go first ({@link Model#collected}), at the run's collections only and never when
 * the host's collector runs by itself. Two things can still keep an object that the program has
 * dropped: a read that the compiler layer has hoisted out of its loop, and a dead local variable
 * in a frame (the JVM may or may not treat it as live; the interpreter does). Neither clears a
 * reference whose referent is live.
 */
public final class Gc {
    private static final int SOFT = 0;
    private static final int WEAK = 1;
    private static final int PHANTOM = 2;

    public static final class Entry {
        public final java.lang.ref.WeakReference<Object> reference;
        public final int kind;
        /** The process whose reference it is, by its class loader: only its own collections clear it. */
        final Object process;

        /** What the clearing of the reference comes after is published through this; null if it has no queue to tell of it. */
        final Object order;

        public Object referent;

        Entry(Object reference, Object referent, int kind, Object process, boolean queued) {
            this.order = queued ? new Object() : null;
            this.reference = new java.lang.ref.WeakReference<>(reference);
            this.referent = referent;
            this.kind = kind;
            this.process = process;
        }
    }

    private final WeakIdentityMap<Entry> entries = new WeakIdentityMap<>();
    /** Drops the sandbox's own bookkeeping for objects that are gone, which may hold others. */
    private final Runnable expunge;
    /** The reference entries, in creation order: the precise collector's processing, deterministic. */
    public final List<Entry> all = new ArrayList<>();

    /** The host's collector decides what has died, through probes ({@code sandbox.Collector} is the run's own). */
    public Gc(Runnable expunge) {
        this.expunge = expunge;
    }

    void created(Object reference, Object referent, int kind, Object process, boolean queued) {
        Entry e = new Entry(reference, referent, kind, process, queued);
        entries.computeIfAbsent(reference, () -> e);
        all.add(e);
    }

    /** The {@link Entry#order} of a reference. */
    Object order(Object reference) {
        Entry e = entries.get(reference);
        return e == null ? null : e.order;
    }

    public Object get(Object reference) {
        Entry e = entries.get(reference);
        return e == null ? null : e.referent;
    }

    public void clear(Object reference) {
        Entry e = entries.get(reference);
        if (e != null) {
            e.referent = null;
        }
    }

    /** A collection in {@code process}: clears what's unreachable (soft references too if {@code soft}); returns the references cleared. */
    public Object[] collect(boolean soft, Object process) {
        all.removeIf(e -> e.reference.get() == null || e.referent == null);
        List<Entry> candidates = new ArrayList<>();
        for (Entry e : all) {
            if (e.process == process && (e.kind != SOFT || soft)) {
                candidates.add(e);
            }
        }
        if (candidates.isEmpty()) {
            return new Object[0];
        }
        List<java.lang.ref.WeakReference<Object>> probes = probe(candidates);
        hostGc(probes, expunge);
        return restore(candidates, probes);
    }

    // Each step its own method, so no frame of ours holds a referent while the host GC runs.

    private static List<java.lang.ref.WeakReference<Object>> probe(List<Entry> candidates) {
        List<java.lang.ref.WeakReference<Object>> probes = new ArrayList<>(candidates.size());
        for (Entry e : candidates) {
            probes.add(new java.lang.ref.WeakReference<>(e.referent));
            e.referent = null;
        }
        return probes;
    }

    private static void hostGc(List<java.lang.ref.WeakReference<Object>> probes, Runnable expunge) {
        // A full collection clears every weakly reachable referent. Then the sandbox forgets what
        // it kept about the dead (e.g. the memory model's record of a dead array's elements),
        // which may free more: again, until a collection frees nothing new.
        int dead = -1;
        for (int round = 0; round < 8; round++) {
            System.gc();
            expunge.run();
            int now = 0;
            for (java.lang.ref.WeakReference<Object> p : probes) {
                now += p.get() == null ? 1 : 0;
            }
            if (now == dead) {
                return;
            }
            dead = now;
        }
    }

    private static Object[] restore(List<Entry> candidates, List<java.lang.ref.WeakReference<Object>> probes) {
        List<Object> cleared = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            Entry e = candidates.get(i);
            e.referent = probes.get(i).get();
            Object reference = e.reference.get();
            if (e.referent == null && reference != null) {
                cleared.add(reference);
            }
        }
        return cleared.toArray();
    }
}
