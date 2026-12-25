package nz.rd.determino.interp.cpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import nz.rd.determino.interp.sched.Chooser;

/**
 * POWER's memory in steps and views: the shape of {@link Arm64Views} (memory is the list of writes in the order made,
 * a thread's views say how far into it the thread has seen), with POWER's instructions. The spec's power.md gives its
 * rules as relations over a whole execution (W1 to W4); this is an operational reading that is meant to give only
 * outcomes those rules allow, and plainly gives fewer.
 *
 * <p>Modelled, by power.md's rules:
 * <ul>
 * <li>P1: per place one order of stores; a thread's loads of a place never go back.
 * <li>K8: a load may take any write to its place not older than what its place and its kept order say it has seen, so
 * loads pass earlier loads and stores (F1 store buffering, F3 message passing, F2 with plain loads).
 * <li>K1, K2: a value's dependency is how far its sources reach; a load is not before the loads its address comes from.
 * <li>K7: a thread's own store is read back with the view of the store's sources, not of its place in memory.
 * <li>K4, K5, K5a, B4: a branch records what it depended on; {@code isync} puts later loads after that.
 * <li>B1 {@code sync}: everything after is after every access before. B2 {@code lwsync}: the same but for a store
 * then a load. Both are cumulative here because memory is one list.
 * <li>P3, A5, A6: a load-and-reserve with its store-conditional that succeeds is one step that reads the last write
 * and writes directly after it, and is no barrier. One that leaves on a mismatch is a load. A8: nothing is read back
 * from a store-conditional's store early (the stronger reading of an open point).
 * </ul>
 *
 * <p>Left out, so that these outcomes are <em>not reached</em>:
 * <ul>
 * <li>P2: a store here reaches every thread at once (one list). So two readers disagree only through loads that pass
 * each other: F2 with a dependency or {@code lwsync} between the reader's loads, and F4, are not reached.
 * <li>No store is made before an earlier instruction of its thread (no promise): F5 load buffering is not reached.
 * K2, K3 and a store's place after its thread's {@code lwsync} would only matter with that, and are not kept here.
 * <li>A3: a store-conditional never fails without cause. A7 is then moot.
 * <li>{@code eieio} (B3, B5) is not a kind of barrier here: no table emits it.
 * </ul>
 * POWER has no acquire or release instructions (A9): the kinds of load and store are ignored.
 */
public final class PowerViews implements Memory {
    private static final class ThreadViews {
        final Map<Loc, Long> coh = new HashMap<>();
        final Map<Loc, long[]> forward = new HashMap<>(); // place -> {time, view} of this thread's last write
        long vrOld, vwOld, vrNew, vCap;
    }

    private final Chooser chooser;
    private final List<ThreadViews> threads = new ArrayList<>();
    /** For each place written since there were two threads: the times of its writes, and their values; time 0 is the value before. */
    private final Map<Loc, List<Long>> times = new HashMap<>();
    private final Map<Loc, List<Object>> values = new HashMap<>();
    private long now;
    private long lastDep;
    private boolean concurrent;

    public PowerViews(Chooser chooser) {
        this.chooser = chooser;
    }

    private ThreadViews views(int thread) {
        while (threads.size() <= thread) {
            threads.add(new ThreadViews());
        }
        return threads.get(thread);
    }

    private List<Long> writes(Loc loc) {
        List<Long> ts = times.get(loc);
        if (ts == null) {
            times.put(loc, ts = new ArrayList<>(List.of(0L)));
            List<Object> vs = new ArrayList<>();
            vs.add(loc.peek());
            values.put(loc, vs);
        }
        return ts;
    }

    @Override
    public Object load(int thread, Loc loc, long va, LoadKind kind) {
        if (!concurrent) {
            lastDep = 0;
            return loc.peek();
        }
        ThreadViews v = views(thread);
        long pre = Math.max(va, v.vrNew);
        return finishLoad(v, loc, va, pre, pick(loc, Math.max(pre, v.coh.getOrDefault(loc, 0L)), null));
    }

    /**
     * The index of the write a read takes: the last one not after {@code seen}, or any later one. A pair that would
     * write ({@code update} not null) takes the newest, or an older one on which it leaves without writing. Choice 0
     * is the newest.
     */
    private int pick(Loc loc, long seen, UnaryOperator<Object> update) {
        List<Long> ts = writes(loc);
        int last = ts.size() - 1;
        int first = last;
        while (first > 0 && ts.get(first) > seen) {
            first--;
        }
        List<Integer> ok = new ArrayList<>();
        for (int i = last; i >= first; i--) {
            if (update == null || i == last || update.apply(values.get(loc).get(i)) == NO_WRITE) {
                ok.add(i);
            }
        }
        return ok.size() == 1 ? ok.get(0) : ok.get(chooser.choose("read", ok.size()));
    }

    private Object finishLoad(ThreadViews v, Loc loc, long va, long pre, int pick) {
        long t = times.get(loc).get(pick);
        long[] f = v.forward.get(loc);
        long post = Math.max(pre, f != null && f[0] == t ? f[1] : t);
        v.coh.merge(loc, post, Math::max);
        v.vrOld = Math.max(v.vrOld, post);
        v.vCap = Math.max(v.vCap, va);
        lastDep = post;
        return values.get(loc).get(pick);
    }

    @Override
    public long lastDep() {
        return lastDep;
    }

    @Override
    public void store(int thread, Loc loc, Object value, long va, long vd, StoreKind kind) {
        if (!concurrent) {
            loc.poke(value);
            return;
        }
        ThreadViews v = views(thread);
        long t = append(loc, value);
        v.coh.put(loc, t);
        v.vwOld = Math.max(v.vwOld, t);
        v.vCap = Math.max(v.vCap, va);
        v.forward.put(loc, new long[] {t, Math.max(va, vd)});
    }

    private long append(Loc loc, Object value) {
        writes(loc).add(++now);
        values.get(loc).add(value);
        loc.poke(value);
        return now;
    }

    @Override
    public Object atomic(int thread, Loc loc, long va, long vd, UnaryOperator<Object> update, LoadKind load, StoreKind store) {
        if (!concurrent) {
            lastDep = 0;
            Object old = loc.peek();
            Object w = update.apply(old);
            if (w != NO_WRITE) {
                loc.poke(w);
            }
            return old;
        }
        ThreadViews v = views(thread);
        long pre = Math.max(va, v.vrNew);
        Object old = finishLoad(v, loc, va, pre, pick(loc, Math.max(pre, v.coh.getOrDefault(loc, 0L)), update));
        long dep = lastDep;
        Object w = update.apply(old);
        if (w != NO_WRITE) {
            store(thread, loc, w, va, Math.max(vd, dep), store);
            v.forward.remove(loc); // A8
        }
        lastDep = dep;
        return old;
    }

    @Override
    public void barrier(int thread, Barrier b) {
        if (!concurrent) {
            return;
        }
        ThreadViews v = views(thread);
        switch (b) {
            case FULL -> v.vrNew = Math.max(v.vrNew, Math.max(v.vrOld, v.vwOld)); // B1
            case LWSYNC -> v.vrNew = Math.max(v.vrNew, v.vrOld); // B2: later loads after earlier loads; stores are in order anyway
            case ISYNC -> v.vrNew = Math.max(v.vrNew, v.vCap); // K5, K5a
            default -> throw new IllegalArgumentException(b + " is not a POWER barrier");
        }
    }

    @Override
    public void branch(int thread, long dep) {
        if (concurrent) {
            ThreadViews v = views(thread);
            v.vCap = Math.max(v.vCap, dep);
        }
    }

    @Override
    public long published(int thread) {
        if (!concurrent) {
            return 0;
        }
        ThreadViews p = views(thread);
        long seen = Math.max(Math.max(p.vrOld, p.vwOld), p.vrNew);
        for (long c : p.coh.values()) {
            seen = Math.max(seen, c);
        }
        return seen;
    }

    @Override
    public void observes(int thread, long stamp) {
        ThreadViews v = views(thread);
        v.vrNew = Math.max(v.vrNew, stamp);
    }

    @Override
    public void concurrent() {
        concurrent = true;
    }

    @Override
    public boolean storesOrdered() {
        return true;
    }

    @Override
    public String name() {
        return "POWER (views, one order of stores, no promises)";
    }
}
