package nz.rd.determino.interp.vm;

import java.util.Map;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.vm.GuestThread.Stood;

/**
 * Whether threads go round, waiting awake for what another will do. Time may pass then for one that sleeps
 * ({@link Events#offerTime}), so a thread that only takes a while must not be taken for one that goes round: else an
 * hour passes beside a pool's thread that is about to end, and a program is blamed for a time limit it never comes to.
 * A thread has come round when it stands where it stood, its own variables are as they were, and so is every
 * place that any thread has written to meanwhile. A loop that counts comes round only after very many times.
 */
final class Laps {
    /** So many laps, and the thread is taken to go round. After Thread.yield or onSpinWait a lap counts for seven. */
    static final int ROUND = 20;
    /** So many, and time is offered before the thread's own steps; so many times at one place, and the others are offered before it. */
    static final int LONG = 400;
    /** So many times at one place, whatever has changed: a loop that waits and counts its turns. */
    static final int VERY_LONG = 2000;

    /**
     * The places written to since the laps began: once, and more often. Only those of the second kind are looked at. A
     * loop that counts in a place writes there each time; the fields of new objects are many, and most are written once.
     */
    private final Map<Loc.Holder, java.util.Set<Integer>> once = new java.util.IdentityHashMap<>();
    private final Map<Loc.Holder, java.util.Set<Integer>> written = new java.util.IdentityHashMap<>();

    void written(Loc.Holder holder, int index) {
        if (!once.computeIfAbsent(holder, k -> new java.util.HashSet<>()).add(index)) {
            written.computeIfAbsent(holder, k -> new java.util.HashSet<>()).add(index);
        }
    }

    /** The thread begins a step. Whether it has been at this place very often. */
    boolean stands(GuestThread t, boolean someTimeLimit) {
        if (t.frames.isEmpty()) {
            return false;
        }
        Frame f = t.top();
        if (someTimeLimit) {
            int n = t.laps.merge(new Stood(f.m, f.pc, seen(t)), t.letOthersGo > 0 ? 7 : 1, (a, b) -> Math.min(LONG, a + b));
            t.mostLaps = Math.max(t.mostLaps, n);
        }
        int n = t.stoodAt.merge(new Stood(f.m, f.pc, 0), 1, (a, b) -> Math.min(VERY_LONG, a + b));
        t.mostStood = Math.max(t.mostStood, n);
        return n >= LONG;
    }

    static boolean goesRound(GuestThread t, int laps) {
        return t.mostLaps >= laps || t.mostStood >= VERY_LONG;
    }

    void begin(Iterable<GuestThread> threads) {
        once.clear();
        written.clear();
        for (GuestThread t : threads) {
            t.stoodAt.clear();
            t.laps.clear();
            t.mostStood = 0;
            t.mostLaps = 0;
        }
    }

    /** One number for the thread's variables, in all its calls, and for what stands in the places written. */
    private long seen(GuestThread t) {
        long h = 1;
        for (Frame f : t.frames) {
            h = mix(h, f.m.key().hashCode());
            h = mix(h, f.pc);
            for (Object v : f.locals) {
                h = mix(h, value(v));
            }
            for (int i = 0; i < f.sp; i++) {
                h = mix(h, value(f.stack[i]));
            }
        }
        long places = 0;
        for (Map.Entry<Loc.Holder, java.util.Set<Integer>> e : written.entrySet()) {
            long id = nz.rd.determino.interp.sched.Places.holderId(e.getKey());
            for (int index : e.getValue()) {
                places += mix(mix(mix(7, id), index), value(e.getKey().peek(index))); // in any order
            }
        }
        return mix(h, places);
    }

    /** A value as a number: an object by its name. One that its processor hasn't loaded yet says nothing. */
    private static long value(Object v) {
        return v == null ? 0 : v instanceof Ref r ? r.id : v instanceof nz.rd.determino.interp.cpu.Late ? 1 : v instanceof Number || v instanceof String ? v.hashCode() : 2;
    }

    private static long mix(long h, long v) {
        h = (h ^ v) * 0x9E3779B97F4A7C15L;
        return h ^ (h >>> 32);
    }
}
