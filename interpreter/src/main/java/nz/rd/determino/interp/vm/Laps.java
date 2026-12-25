package nz.rd.determino.interp.vm;

import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;
import nz.rd.determino.interp.cpu.Late;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.jit.AccessCode;
import nz.rd.determino.interp.jit.Wide;
import nz.rd.determino.interp.sched.Places;
import nz.rd.determino.interp.vm.GuestThread.Stood;

/**
 * Whether threads go round, waiting awake for what another will do. Time may pass then for one that sleeps
 * ({@link Events#offerTime}), so a thread that only takes a while must not be taken for one that goes round: else an
 * hour passes beside a pool's thread that is about to end, and a program is blamed for a time limit it never comes to.
 * A thread has come round when it stands where it stood, its own variables are as they were, and so is all that it has
 * read and written itself meanwhile. What others do is not looked at: that would be a read the thread never offered.
 * Laps count only since the last time that any thread stood where it hadn't stood before, or ended, or a store landed: a thread that went round while
 * another was on its way hasn't yet looked at what that one has done.
 * A loop that counts comes round only after very many times.
 */
final class Laps {
    /** So many laps, and the thread is taken to go round. After Thread.yield or onSpinWait a lap counts for seven. */
    static final int ROUND = 20;
    /** So many, and time is offered before the thread's own steps; so many times at one place, and the others are offered before it. */
    static final int LONG = 400;
    /** So many times at one place, whatever has changed: a loop that waits and counts its turns. */
    static final int VERY_LONG = 2000;

    /** What one thread read or wrote at a place since the laps began: the first value and the last. */
    private static final class Held {
        long first;
        long last;
    }

    /** One thread's places, and one number for those where the last value isn't the first: the fields of new objects, written once, don't count. */
    private static final class Own {
        final Map<Loc, Held> places = new HashMap<>();
        long sum;
        /** How far the thread has moved on in its files and connections: a loop that only reads shows it nowhere else. */
        long moved;

        void sees(Loc loc, long value) {
            Held h = places.get(loc);
            if (h == null) {
                h = new Held();
                h.first = h.last = value;
                places.put(loc, h);
            } else if (h.last != value) {
                sum += part(loc, h.first, value) - part(loc, h.first, h.last);
                h.last = value;
            }
        }

        private static long part(Loc loc, long first, long value) {
            return value == first ? 0 : mix(mix(mix(7, Places.holderId(loc.base)), 4L * loc.index + loc.half), value);
        }
    }

    private final Map<Integer, Own> own = new HashMap<>();
    /** Whether some thread waits with a time limit: only then is anything kept. */
    private boolean on;
    /** How often a thread came to stand where it hadn't stood before, or ended, or a store landed: laps count from the last of these, whosever it was. */
    private long news;
    /** For values written that their processor doesn't have yet: each is taken for a new one. */
    private long unknown;

    /** Something happened that a thread which goes round may not have looked at yet. */
    void news() {
        news++;
    }

    /** The thread's step is over, and the open files and connections stand this much further. */
    void moves(GuestThread t, long by) {
        if (by != 0) {
            own.computeIfAbsent(t.id, i -> new Own()).moved += by;
        }
    }

    private void sees(int thread, Loc loc, Object value) {
        if (on) {
            own.computeIfAbsent(thread, t -> new Own()).sees(loc, value(value));
        }
    }

    private void writes(int thread, Loc loc, Object value) {
        if (on) {
            own.computeIfAbsent(thread, t -> new Own()).sees(loc, value instanceof Late ? mix(3, ++unknown) : value(value));
        }
    }

    /** The same code for each access, and what it reads and writes is kept here. */
    AccessCode listening(AccessCode code) {
        return new AccessCode(code.memory()) {
            @Override
            public Object read(int thread, Loc loc, long addressDep, Mode mode) {
                Object v = code.read(thread, loc, addressDep, mode);
                sees(thread, loc, v);
                return v;
            }

            @Override
            public void write(int thread, Loc loc, Object value, long addressDep, long dataDep, Mode mode) {
                code.write(thread, loc, value, addressDep, dataDep, mode);
                writes(thread, loc, value);
            }

            @Override
            public Object update(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, Mode mode) {
                Object[] written = {Memory.NO_WRITE};
                return updated(thread, loc, code.update(thread, loc, addressDep, dataDep, old -> written[0] = update.apply(old), mode), written[0]);
            }

            @Override
            public Object swap(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, Mode mode) {
                Object[] written = {Memory.NO_WRITE};
                return updated(thread, loc, code.swap(thread, loc, addressDep, dataDep, old -> written[0] = update.apply(old), mode), written[0]);
            }

            private Object updated(int thread, Loc loc, Object old, Object written) {
                if (written == Memory.NO_WRITE) {
                    sees(thread, loc, old);
                } else {
                    writes(thread, loc, written);
                }
                return old;
            }

            @Override
            public void fence(int thread, Fence fence) {
                code.fence(thread, fence);
            }

            @Override
            public Wide.Words words(Wide access) {
                return code.words(access);
            }

            @Override
            public boolean highFirst(Wide.Words words) {
                return code.highFirst(words);
            }

            @Override
            public boolean splitsWide() {
                return code.splitsWide();
            }

            @Override
            public void finalFieldsSet(int thread) {
                code.finalFieldsSet(thread);
            }
        };
    }

    /** The thread begins a step. Whether it has been at this place very often. */
    boolean stands(GuestThread t, boolean someTimeLimit) {
        on = someTimeLimit;
        if (t.frames.isEmpty()) {
            news(); // it ends
            return false;
        }
        Frame f = t.top();
        if (someTimeLimit) {
            Stood at = new Stood(f.m, f.pc, seen(t));
            if (t.known.add(at)) {
                news++;
            }
            if (t.lapsAfter != news) {
                t.lapsAfter = news;
                t.laps.clear();
                t.mostLaps = 0;
            }
            int n = t.laps.merge(at, t.letOthersGo > 0 ? 7 : 1, (a, b) -> Math.min(LONG, a + b));
            t.mostLaps = Math.max(t.mostLaps, n);
        }
        int n = t.stoodAt.merge(new Stood(f.m, f.pc, 0), 1, (a, b) -> Math.min(VERY_LONG, a + b));
        t.mostStood = Math.max(t.mostStood, n);
        return n >= LONG;
    }

    /** @param longEnough whether the threads have worked as long as the wait takes ({@link #outlasted}), or very long: only then is a thread that has been very often at one place taken to go round */
    boolean goesRound(GuestThread t, int laps, boolean longEnough) {
        return t.mostLaps >= laps && t.lapsAfter == news && t.blocker == null || t.mostStood >= VERY_LONG && longEnough;
    }

    /** It has waited and goes on: its laps from before say nothing of what it was woken for. */
    void goesOn(GuestThread t) {
        t.laps.clear();
        t.mostLaps = 0;
    }

    /** It begins to wait. What it did in the step that ends so is news like any other: it stands nowhere else first. */
    void waits(GuestThread t) {
        if (on && !t.frames.isEmpty() && t.known.add(new Stood(t.top().m, t.top().pc, seen(t)))) {
            news();
        }
    }

    /** Whether there are threads that can go on, and each goes round. */
    boolean allGoRound(Iterable<GuestThread> threads, int laps, boolean longEnough) {
        boolean some = false;
        for (GuestThread t : threads) {
            if (t.canRun()) {
                some = true;
                if (!goesRound(t, laps, longEnough)) {
                    return false;
                }
            }
        }
        return some;
    }

    /** A bytecode takes ten nanoseconds, as far as a wait's time limit is held against the work beside it. */
    static final long NANOS = 10;
    void waitBegins(GuestThread t, Iterable<GuestThread> threads, long turns) {
        Map<GuestThread, Long> then = new java.util.IdentityHashMap<>();
        for (GuestThread g : threads) {
            then.put(g, g.worked);
        }
        t.workedThen = then;
        t.turnsThen = turns;
    }

    /** Whether the busiest of the threads that can go on has worked for as long as the wait still has to go. */
    static boolean outlasted(GuestThread waiter, Machine vm) {
        long busiest = 0;
        for (GuestThread t : vm.threads) {
            if (t.canRun()) {
                busiest = Math.max(busiest, t.worked - waiter.workedThen.getOrDefault(t, 0L));
            }
        }
        return busiest * NANOS >= waiter.deadline - vm.os.clock.peekNanos();
    }

    void begin(Iterable<GuestThread> threads) {
        on = true;
        own.clear();
        for (GuestThread t : threads) {
            t.stoodAt.clear();
            t.laps.clear();
            t.known.clear();
            t.mostStood = 0;
            t.mostLaps = 0;
        }
    }

    /** Its laps, as far as they still count. */
    Map<Stood, Integer> of(GuestThread t) {
        return t.lapsAfter == news ? t.laps : Map.of();
    }

    /** One number for the thread's variables, in all its calls, and for what it has read and written. */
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
        if (t.copy != null) {
            h = mix(h, t.copy.at); // how far an array's copy is, element by element, is no variable of the thread's
        }
        Own o = own.get(t.id);
        return o == null ? h : mix(mix(h, o.sum), o.moved);
    }

    /** A value as a number: an object by its name. One that its processor hasn't loaded yet says nothing. */
    private static long value(Object v) {
        return v == null ? 0 : v instanceof Ref r ? r.id : v instanceof Late ? 1 : v instanceof Number || v instanceof String ? v.hashCode() : 2;
    }

    private static long mix(long h, long v) {
        h = (h ^ v) * 0x9E3779B97F4A7C15L;
        return h ^ (h >>> 32);
    }
}
