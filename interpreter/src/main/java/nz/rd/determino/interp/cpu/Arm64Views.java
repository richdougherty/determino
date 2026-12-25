package nz.rd.determino.interp.cpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import nz.rd.determino.interp.sched.Chooser;

/**
 * AArch64's memory in steps and views, after the published operational model that the spec's corpus/promising notes
 * (P1 to P46). Memory is the list of writes in the order made; a thread holds views saying how far into that list it
 * has seen; a read may take any write to its place that is not older than what its views say it has seen (P8);
 * barriers move one view up to another (P13). A value's dependency is the view of what it was computed from (P7).
 *
 * <p>Promises (P12): a thread may put a store into the list before it reaches the instruction. When it reaches a
 * store to that place of that value with nothing the store depends on later than the promise, the store is the
 * promise kept (P10); otherwise it is a new write. The published model lets a thread promise only what, running alone,
 * it would come to store (P24); that is the same as letting it promise anything and counting only the runs that end
 * with every promise kept (P27). This class does the second: {@link #owes} is what the machine asks at a run's end.
 * Which promises are worth trying is not the memory's business: see sched.Promises.
 *
 * <p>A thread never reads its own promise before keeping it if it can read another write: it could no longer keep
 * it (P22).
 *
 * <p>Our reading, not the published model's (which has no atomic instructions, P37): an atomic instruction that writes
 * reads the last write to its place and writes directly after it, so it never keeps a promise; one that doesn't write
 * is a load. With acquire and release marks its write is before everything after it in its thread (the spec's
 * aarch64.md K13, K14). A release store is taken to come after all the thread's earlier loads and stores.
 */
public final class Arm64Views implements Memory {
    private static final class ThreadViews {
        final Map<Loc, Long> coh = new HashMap<>();
        final Map<Loc, long[]> forward = new HashMap<>(); // place -> {time, view} of this thread's last write
        long vrOld, vwOld, vrNew, vwNew, vCap, vRel;
    }

    private record Promise(int thread, Loc loc, Object value, long time) {}

    private final Chooser chooser;
    private final boolean promising;
    private final List<Promise> owed = new ArrayList<>();
    private Stores stores = (thread, loc, value) -> {};
    private final List<ThreadViews> threads = new ArrayList<>();
    /** For each place written since there were two threads: the times of its writes, and their values; time 0 is the value before. */
    private final Map<Loc, List<long[]>> times = new HashMap<>();
    private final Map<Loc, List<Object>> values = new HashMap<>();
    private long now;
    private long lastDep;
    private boolean concurrent;

    public Arm64Views(Chooser chooser, boolean promising) {
        this.chooser = chooser;
        this.promising = promising;
    }

    private ThreadViews views(int thread) {
        while (threads.size() <= thread) {
            threads.add(new ThreadViews());
        }
        return threads.get(thread);
    }

    @Override
    public Object load(int thread, Loc loc, long va, LoadKind kind) {
        if (!concurrent) {
            lastDep = 0;
            return loc.peek();
        }
        ThreadViews v = views(thread);
        long pre = Math.max(va, Math.max(v.vrNew, kind == LoadKind.ACQUIRE ? v.vRel : 0));
        int pick = pickRead(thread, loc, Math.max(pre, v.coh.getOrDefault(loc, 0L)), false, null);
        return finishLoad(v, loc, va, pre, pick, kind);
    }

    /** The index, in the place's list, of the write a read takes: the last one not after {@code seen}, or any later one. */
    private int pickRead(int thread, Loc loc, long seen, boolean atomic, UnaryOperator<Object> update) {
        List<long[]> ts = times.get(loc);
        if (ts == null) {
            return -1;
        }
        int first = ts.size() - 1;
        while (first > 0 && ts.get(first)[0] > seen) {
            first--;
        }
        int last = ts.size() - 1;
        if (atomic) {
            // An instruction that would write on an older value could not write directly after it: those reads don't happen.
            List<Integer> ok = new ArrayList<>();
            for (int i = first; i <= last; i++) {
                if (i == last || update.apply(values.get(loc).get(i)) == NO_WRITE) {
                    ok.add(i);
                }
            }
            // Choice 0 is the newest, so that a chooser that always says 0 doesn't read a stale value for ever in a retry loop.
            return ok.size() == 1 ? ok.get(0) : ok.get(ok.size() - 1 - chooser.choose("read", ok.size()));
        }
        // A thread that read its own promise could no longer keep it: it reads another write if there is one.
        List<Integer> ok = new ArrayList<>();
        for (int i = first; i <= last; i++) {
            if (!ownPromise(thread, loc, ts.get(i)[0])) {
                ok.add(i);
            }
        }
        if (ok.isEmpty()) {
            ok.add(last);
        }
        return ok.size() == 1 ? ok.get(0) : ok.get(ok.size() - 1 - chooser.choose("read", ok.size()));
    }

    private Object finishLoad(ThreadViews v, Loc loc, long va, long pre, int pick, LoadKind kind) {
        long t = pick < 0 ? 0 : times.get(loc).get(pick)[0];
        Object value = pick < 0 ? loc.peek() : values.get(loc).get(pick);
        long[] f = v.forward.get(loc);
        long readView = f != null && f[0] == t ? f[1] : t;
        long post = Math.max(pre, readView);
        v.coh.merge(loc, post, Math::max);
        v.vrOld = Math.max(v.vrOld, post);
        if (kind != LoadKind.PLAIN) {
            v.vrNew = Math.max(v.vrNew, post);
            v.vwNew = Math.max(v.vwNew, post);
        }
        v.vCap = Math.max(v.vCap, va);
        lastDep = post;
        return value;
    }

    @Override
    public long lastDep() {
        return lastDep;
    }

    private boolean ownPromise(int thread, Loc loc, long time) {
        for (Promise p : owed) {
            if (p.thread == thread && p.time == time && p.loc.equals(loc)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void store(int thread, Loc loc, Object value, long va, long vd, StoreKind kind) {
        if (!concurrent) {
            loc.poke(value);
            return;
        }
        write(thread, loc, value, va, vd, kind, true);
    }

    /** A store. One that is no part of an atomic instruction keeps the thread's promise of it, if nothing it depends on is later than the promise (P12). */
    private void write(int thread, Loc loc, Object value, long va, long vd, StoreKind kind, boolean plain) {
        ThreadViews v = views(thread);
        long pre = Math.max(Math.max(va, vd), Math.max(v.vwNew, v.vCap));
        if (kind == StoreKind.RELEASE) {
            pre = Math.max(pre, Math.max(v.vrOld, v.vwOld));
        }
        long coh = v.coh.getOrDefault(loc, 0L);
        Promise kept = null;
        for (Promise p : owed) {
            if (plain && p.thread == thread && p.loc.equals(loc) && Objects.equals(p.value, value) && pre < p.time && coh < p.time) {
                kept = p;
                break;
            }
        }
        long t;
        if (kept != null) {
            owed.remove(kept);
            t = kept.time;
        } else {
            if (plain) {
                stores.stored(thread, loc, value);
            }
            t = append(loc, value);
        }
        v.coh.put(loc, t);
        v.vwOld = Math.max(v.vwOld, t);
        v.vCap = Math.max(v.vCap, va);
        if (kind == StoreKind.RELEASE) {
            v.vRel = Math.max(v.vRel, t);
        }
        v.forward.put(loc, new long[] {t, Math.max(va, vd)});
    }

    @Override
    public boolean promises() {
        return promising;
    }

    @Override
    public void promise(int thread, Loc loc, Object value) {
        owed.add(new Promise(thread, loc, value, append(loc, value)));
    }

    @Override
    public boolean owes(int thread) {
        for (Promise p : owed) {
            if (p.thread == thread) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean owes(int thread, Loc loc) {
        for (Promise p : owed) {
            if (p.thread == thread && p.loc.equals(loc)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void tell(Stores stores) {
        this.stores = stores;
    }

    private long append(Loc loc, Object value) {
        List<long[]> ts = times.get(loc);
        if (ts == null) {
            times.put(loc, ts = new ArrayList<>());
            values.put(loc, new ArrayList<>());
            ts.add(new long[] {0});
            values.get(loc).add(loc.peek());
        }
        long t = ++now;
        ts.add(new long[] {t});
        values.get(loc).add(value);
        loc.poke(value);
        return t;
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
        long pre = Math.max(va, Math.max(v.vrNew, load == LoadKind.ACQUIRE ? v.vRel : 0));
        if (times.get(loc) == null) {
            append0(loc);
        }
        int pick = pickRead(thread, loc, Math.max(pre, v.coh.getOrDefault(loc, 0L)), true, update);
        Object old = finishLoad(v, loc, va, pre, pick, load);
        long dep = lastDep;
        Object w = update.apply(old);
        if (w != NO_WRITE) {
            write(thread, loc, w, va, Math.max(vd, dep), store, false);
            v.forward.remove(loc); // as from an exclusive write: nothing is forwarded (P9)
            if (load == LoadKind.ACQUIRE && store == StoreKind.RELEASE) {
                v.vrNew = Math.max(v.vrNew, now);
                v.vwNew = Math.max(v.vwNew, now);
            }
            dep = Math.max(dep, 0);
        }
        lastDep = dep;
        return old;
    }

    private void append0(Loc loc) {
        List<long[]> ts = new ArrayList<>();
        ts.add(new long[] {0});
        times.put(loc, ts);
        List<Object> vs = new ArrayList<>();
        vs.add(loc.peek());
        values.put(loc, vs);
    }

    @Override
    public void barrier(int thread, Barrier b) {
        if (!concurrent) {
            return;
        }
        ThreadViews v = views(thread);
        switch (b) {
            case FULL -> {
                long n = Math.max(v.vrOld, v.vwOld);
                v.vrNew = Math.max(v.vrNew, n);
                v.vwNew = Math.max(v.vwNew, n);
            }
            case LOAD -> {
                v.vrNew = Math.max(v.vrNew, v.vrOld);
                v.vwNew = Math.max(v.vwNew, v.vrOld);
            }
            case STORE -> v.vwNew = Math.max(v.vwNew, v.vwOld);
            default -> throw new IllegalArgumentException(b + " is not an AArch64 barrier");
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
        long seen = Math.max(Math.max(p.vrOld, p.vwOld), Math.max(p.vrNew, p.vwNew));
        for (long c : p.coh.values()) {
            seen = Math.max(seen, c);
        }
        return seen;
    }

    @Override
    public void observes(int thread, long stamp) {
        ThreadViews v = views(thread);
        v.vrNew = Math.max(v.vrNew, stamp);
        v.vwNew = Math.max(v.vwNew, stamp);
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
        return promising ? "AArch64 (views and promises)" : "AArch64 (views, no promises)";
    }
}
