package nz.rd.determino.interp.sched;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.vm.GuestThread;
import nz.rd.determino.interp.vm.Klass;
import nz.rd.determino.interp.vm.Obj;
import nz.rd.determino.interp.vm.Ref;

/**
 * Which places need scheduling. Most places a program touches are never raced on: one thread only touches them, or
 * they are only read, or every two accesses are ordered (the thread was started later; it read what the other wrote).
 * An access to such a <em>quiet</em> place commutes with every step of the other threads that could come between, so
 * no order of it against them need be tried: it is done together with its thread's last scheduled step.
 *
 * <p>Which places are quiet isn't known before running. A search starts by taking every place as quiet. Each run
 * keeps, for each thread, a clock of the accesses it comes after. Two accesses to a quiet place, one a write, of
 * which the later doesn't come after the earlier by those clocks, are a race: the place is <em>loud</em> from then
 * on, its accesses are scheduled steps, and the search starts again. Its answer counts only once a whole pass found no
 * new loud place. A place is named by who made its holder and as which of their allocations: the same in every run of
 * one program.
 *
 * <p>A place need not be a field. Whatever two threads share, so that what one finds depends on whether the other came
 * first, is one: a monitor, a class's initialization, the machine's clock, its counter of identity hashes, its table
 * of interned strings. The machine gives each a holder and an index.
 *
 * <p>A single run (a script, a random run) needs none of this and uses {@link #ALL_LOUD}.
 */
public class Places {
    /** Every access is scheduled. */
    public static final Places ALL_LOUD = new Places() {
        @Override
        public boolean loud(Loc.Holder holder, int index) {
            return true;
        }

        @Override
        public void quietAccess(GuestThread t, Loc.Holder holder, int index, boolean write) {}

        @Override
        public void loudAccess(GuestThread t, Loc.Holder holder, int index, boolean write) {}

        @Override
        public void goesRound(GuestThread t) {}

        @Override
        public void started(GuestThread parent, GuestThread child) {}

        @Override
        public void joined(GuestThread joiner, GuestThread ended) {}

        @Override
        public boolean loudId(long holder, int index) {
            return true;
        }

        @Override
        public int[] clockOf(GuestThread t) {
            return NO_CLOCK; // not null: a class is known to be initialized while threads ran by having one kept
        }

        @Override
        public void after(GuestThread t, int[] clock) {}

        @Override
        public boolean interns() {
            return true;
        }

        @Override
        public void someInterns() {}

        @Override
        public void initializing(String klass) {}

        @Override
        public void notEarly(String klass) {}

        @Override
        public boolean searching() {
            return false;
        }
    };

    /**
     * The names of three places of the machine's that are no field: the clock (every reading moves it on), the counter
     * that identity hashes are given from, and the table of interned strings (a place for each text, by its hash).
     */
    public static final long CLOCK = 3L << 60 | 1, IDENTITY_HASHES = 3L << 60 | 2, INTERNED_STRINGS = 3L << 60 | 3;
    /** The state of a class's initialization, as a place of the class: beside its static fields, which are numbered from 0. */
    public static final int INITIALIZATION = -1;
    /** An object's monitor, as a place of the object: who owns it, who waits. */
    public static final int MONITOR = -1;

    private static final int[] NO_CLOCK = {};

    private record Key(long holder, int index) {}

    /** What a run has seen of one place: its last write, and each thread's last read. */
    private static final class Seen {
        int writer = -1;
        int writeEpoch;
        int[] writeClock;
        int[] readEpochs = new int[0];
    }

    private final Set<Key> loud = new HashSet<>();
    private final List<String> names = new ArrayList<>();
    private final Map<Key, Seen> seen = new HashMap<>();
    private final Map<Integer, int[]> clocks = new HashMap<>();
    /** The places touched since a second thread was started: what {@link #state} tells of. */
    private final Set<Key> shared = new HashSet<>();
    private boolean foundNew;
    private boolean readsOrder = true;

    /**
     * Whether a class of the JDK's that a run initializes while threads run is initialized before the first thread
     * starts, from the search's next round on ({@code Referee.jdkEarly}). Set when the search starts.
     */
    public boolean jdkEarly;
    /** Those classes, in the order their initializations began. */
    private final Set<String> early = new java.util.LinkedHashSet<>();
    /** Whether some run had a thread intern a string itself ({@code String.intern}) while others ran. */
    private boolean interns;

    /**
     * The classes to initialize before there is a second thread: the JDK's own that earlier runs initialized while
     * threads ran. As if the program had used them earlier. Otherwise who initializes each, and who waits for it, is
     * a step, and a search tries every order of them: eight such classes made 137 runs into more than 60,000. Merely
     * not making those steps would be wrong: the second thread to use a class comes after all the first did, and that
     * hides the program's own races.
     */
    public java.util.Collection<String> early() {
        return early;
    }

    /**
     * A class's initialization began while threads ran. One of the JDK's is initialized early from the next round on,
     * and in the order they began: that is an order a run had. (By the order they ended, a class that another's
     * initializer first uses came before that other, and of two classes that need each other the wrong one began:
     * JDK 25's PrimitiveClassDescImpl before ConstantDescs, whose initializer then failed as in no run.)
     */
    public void initializing(String klass) {
        if (jdkEarly && ofTheJdk(klass) && !late.contains(klass) && early.add(klass)) {
            foundNew = true;
        }
    }

    /** Classes that were initialized early and met the program there (see {@code vm.EarlyWatch}): never early again. */
    private final Set<String> late = new java.util.HashSet<>();

    /**
     * Whether a class that was taken out of the early ones is initialized as one step: the thread that first uses it
     * runs its initializer to the end without stopping inside ({@code Machine.inOneStep}). That is a schedule a JVM
     * has, which the early one was not; and it costs a fraction of what the initializer costs step by step (a
     * property that ForkJoinPool's initializer reads, set by another thread, on x86: 3,452 runs step by step, 246 as
     * one step, the same outcomes). Off with {@code -Dinterp.lateInit=steps}.
     */
    private final boolean lateInOneStep = !"steps".equals(System.getProperty("interp.lateInit"));

    /** The loud places that a class's one-step initialization was seen to touch: its step is offered as touching them. */
    private final Map<String, Sleep.Footprint> stepTouches = new HashMap<>();

    /** Classes whose one step waited, or did what has no single place: the step is offered as touching everything. */
    private final Set<String> wide = new HashSet<>();

    /** The classes taken out of the early ones, by name, in order. */
    public List<String> notEarly() {
        return late.stream().sorted().toList();
    }

    /**
     * Not in a search that stops at every place ({@link #everywhere}): the one step would have to be offered as
     * touching everything, and that cost three times the runs of the initializer step by step (the property race,
     * sequential: 11,410 against 3,696).
     */
    public boolean oneStep(String klass) {
        return lateInOneStep && !everywhere && late.contains(klass);
    }

    /** What the class's one step is to be offered with, besides its own place; null: nothing known. */
    public Sleep.Footprint stepTouches(String klass) {
        return stepTouches.get(klass);
    }

    /** The one step of a class's initialization comes to a loud place: from the next round on its offer says so. */
    public void stepTouches(String klass, long holder, int index, boolean write) {
        Sleep.Footprint f = stepTouches.getOrDefault(klass, Sleep.Footprint.NOTHING);
        for (long[] p : f.places()) {
            if (p[0] == holder && p[1] == index && (p[2] == 1 || !write)) {
                return;
            }
        }
        stepTouches.put(klass, f.and(holder, index, write));
        foundNew = true;
    }

    public boolean wide(String klass) {
        return wide.contains(klass);
    }

    public void widen(String klass) {
        if (wide.add(klass)) {
            foundNew = true;
        }
    }

    /**
     * An early initialization touched what the program touched before it first used the class: the run is not one
     * a JVM has. The class is initialized where the program comes to it, from the next round on.
     */
    public void notEarly(String klass) {
        early.remove(klass);
        late.add(klass);
        foundNew = true;
    }

    private static boolean ofTheJdk(String klass) {
        return klass.startsWith("java/") || klass.startsWith("jdk/") || klass.startsWith("sun/") || klass.startsWith("javax/") || klass.startsWith("com/sun/");
    }

    /**
     * Whether a string constant's first use counts as an access to the table of interned strings. It gives the same
     * object whichever thread comes first, unless a thread also interns a string of its own: so only once a run has
     * shown one to, found out like a race.
     */
    public boolean interns() {
        return interns;
    }

    /** A thread interns a string of its own while others run. */
    public void someInterns() {
        if (!interns) {
            interns = true;
            foundNew = true;
        }
    }

    /** Whether this is a depth-first search by scripts, in which steps tried before may sleep ({@link Sleep}). */
    public boolean searching() {
        return true;
    }

    /** The holder's name: the same in every run of a program. */
    public static long holderId(Loc.Holder holder) {
        return holder instanceof Ref r ? r.id : holder instanceof Klass k ? k.id : holder instanceof Loc.Cell c ? c.id : unnamed(holder);
    }

    private static long unnamed(Loc.Holder holder) {
        throw new IllegalStateException("a holder with no name that is the same in every run: " + holder);
    }

    private static Key key(Loc.Holder holder, int index) {
        return new Key(holderId(holder), index);
    }

    /**
     * With this set, every place counts as raced on from the start: nothing is left out of the schedule for being
     * touched by one thread only. For comparing a search against one that leaves that out.
     */
    public boolean everywhere;

    /** While this is set, every place asked about becomes loud: a run is being brought to a moment of another, in which it may have been. */
    public boolean askedAreLoud;

    public boolean loud(Loc.Holder holder, int index) {
        if (askedAreLoud) {
            stopAt(holder, index);
        }
        return everywhere || loud.contains(key(holder, index));
    }

    /** Makes accesses to this place steps, whether threads race on it or not: somebody wants to stop there. */
    public void stopAt(Loc.Holder holder, int index) {
        if (!everywhere && loud.add(key(holder, index))) {
            foundNew = true;
        }
    }

    /** As {@link #loud}, for a place given by its holder's name. */
    public boolean loudId(long holder, int index) {
        if (askedAreLoud && !everywhere && loud.add(new Key(holder, index))) {
            foundNew = true;
        }
        return everywhere || loud.contains(new Key(holder, index));
    }

    /**
     * Whether reading a write puts the reader after all its writer came after. In a memory that keeps each thread's
     * stores in order it does. Where a store may be seen before an earlier one of its thread (promises) it doesn't:
     * the object may be read before the field stored into it "earlier". The machine says which memory it has.
     */
    public void readsOrder(boolean readsOrder) {
        this.readsOrder = readsOrder;
    }

    /** The loud places, as found, for reports. */
    public List<String> names() {
        return names;
    }

    public static String describe(Loc.Holder holder, int index) {
        if (index < 0) {
            return (holder instanceof Klass ? "initialization of " : "monitor of ") + holder;
        }
        if (holder instanceof Loc.Cell c && (c.id == CLOCK || c.id == IDENTITY_HASHES || c.id == INTERNED_STRINGS)) {
            return c.id == CLOCK ? "the clock" : c.id == INTERNED_STRINGS ? "an interned string" : index == 0 ? "the next identity hash" : "an object's identity hash";
        }
        if (holder instanceof Klass k) {
            for (Klass.Field f : k.declaredFields()) {
                if (f.isStatic() && f.slot == index) {
                    return f.toString();
                }
            }
        }
        if (holder instanceof Obj o) {
            return o + "." + o.klass.instanceField(index).name;
        }
        return holder + "[" + index + "]";
    }

    /** An access to a place taken as quiet. If it races with an earlier one, the place is loud from now on. */
    public void quietAccess(GuestThread t, Loc.Holder holder, int index, boolean write) {
        Key k = key(holder, index);
        if (access(t, k, write) && loud.add(k)) {
            foundNew = true;
            names.add(describe(holder, index));
        }
    }

    /** A scheduled access to a loud place (a monitor's use counts as a write). */
    public void loudAccess(GuestThread t, Loc.Holder holder, int index, boolean write) {
        access(t, key(holder, index), write);
    }

    /**
     * The run was cut with this thread long on its way and no scheduled step since: it may be waiting for another to
     * write what it reads, and that one never comes to its turn. A read that no write has raced with looks quiet, so
     * what the thread has read lately is loud from now on. (From the library's side.) "Lately" is within its
     * last {@link #LATELY} counts: a thread's count goes on when it writes, and a loop that waits may also count its
     * turns in a field of its own, so "since its last write" could be nothing at all at the moment of the cut.
     * Making too much loud costs runs and loses nothing.
     */
    public void goesRound(GuestThread t) {
        int now = clock(t)[t.id];
        seen.forEach((k, s) -> {
            if (t.id < s.readEpochs.length && s.readEpochs[t.id] > now - LATELY && s.readEpochs[t.id] > 0 && loud.add(k)) {
                foundNew = true;
                names.add("read by a thread that goes round: " + Long.toHexString(k.holder()) + "." + k.index());
            }
        });
    }

    private static final int LATELY = 100;

    /** A thread comes after everything its starter did before starting it. */
    public void started(GuestThread parent, GuestThread child) {
        int[] c = Arrays.copyOf(clock(parent), Math.max(clock(parent).length, child.id + 1));
        c[child.id] = 1;
        clocks.put(child.id, c);
        told(parent);
    }

    /** All the thread comes after, now: kept where a later thread will come after it without an access (a class's initialization). */
    public int[] clockOf(GuestThread t) {
        int[] c = clock(t).clone();
        told(t);
        return c;
    }

    /**
     * The thread's own count goes on only when its clock has been handed to someone (a thread started, a write that
     * may be read, a kept clock): what it does from now on, nobody comes after by that. So a thread that only reads
     * keeps its clock, and two runs that made the same writes in another order come to the same clocks.
     */
    private void told(GuestThread t) {
        clock(t)[t.id]++;
    }

    /** The thread comes after all that a kept clock says. */
    public void after(GuestThread t, int[] clock) {
        join(t, clock);
    }

    /** A thread that waited for another's end comes after everything the other did. */
    public void joined(GuestThread joiner, GuestThread ended) {
        join(joiner, clocks.get(ended.id));
    }

    /**
     * One access, on the thread's clock. A thread comes after another's access only by being started after it or by
     * reading what it wrote (and then after all that the writer came after): orders that hold in every run in which
     * the same values flow. An order that merely happened (who took a lock first) is not one. Returns whether this
     * access and an earlier one of another thread, one of them a write, are unordered: a race.
     */
    private boolean access(GuestThread t, Key k, boolean write) {
        Seen s = seen.computeIfAbsent(k, x -> new Seen());
        int[] c = clock(t);
        if (clocks.size() > 1) {
            shared.add(k);
        }
        boolean race = s.writer >= 0 && s.writer != t.id && s.writeEpoch > at(c, s.writer);
        if (write) {
            for (int other = 0; other < s.readEpochs.length && !race; other++) {
                race = other != t.id && s.readEpochs[other] > at(c, other);
            }
            s.writer = t.id;
            s.writeEpoch = c[t.id];
            s.writeClock = c.clone();
            told(t);
        } else {
            c = readsOrder ? join(t, s.writeClock) : c;
            if (s.readEpochs.length <= t.id) {
                s.readEpochs = Arrays.copyOf(s.readEpochs, t.id + 1);
            }
            s.readEpochs[t.id] = c[t.id];
        }
        return race;
    }

    private static int at(int[] clock, int thread) {
        return thread < clock.length ? clock[thread] : 0;
    }

    private int[] clock(GuestThread t) {
        int[] c = clocks.get(t.id);
        if (c == null || c.length <= t.id) {
            c = c == null ? new int[t.id + 1] : Arrays.copyOf(c, t.id + 1);
            c[t.id] = Math.max(c[t.id], 1); // 0 is "nothing of this thread's"
            clocks.put(t.id, c);
        }
        return c;
    }

    private int[] join(GuestThread t, int[] other) {
        int[] c = clock(t);
        if (other == null) {
            return c;
        }
        if (other.length > c.length) {
            c = Arrays.copyOf(c, other.length);
            clocks.put(t.id, c);
        }
        for (int i = 0; i < other.length; i++) {
            c[i] = Math.max(c[i], other[i]);
        }
        return c;
    }

    /** These loud places as they are now, for one run made again: nothing new is found loud, and no step sleeps. */
    public Places fixed() {
        Places p = new Places() {
            @Override
            public boolean searching() {
                return false;
            }

            @Override
            public void quietAccess(GuestThread t, Loc.Holder holder, int index, boolean write) {}

            @Override
            public void goesRound(GuestThread t) {}

            @Override
            public void someInterns() {}
        };
        p.loud.addAll(loud);
        p.names.addAll(names);
        // What else decides which steps there are: the run made again must have the same.
        p.everywhere = everywhere;
        p.early.addAll(early);
        p.interns = interns;
        return p;
    }

    /** The loud places as words, {@code holder.index}, in order; null if every place is. */
    List<String> words() {
        return this == ALL_LOUD ? null : loud.stream().sorted(java.util.Comparator.comparingLong(Key::holder).thenComparingInt(Key::index))
                .map(k -> Long.toHexString(k.holder()) + "." + k.index()).toList();
    }

    /** From {@link #words} and {@link #earlyWords}; {@code interns}: see {@link #interns()}. */
    static Places ofWords(List<String> words, List<String> early, boolean interns) {
        Places p = new Places();
        for (String w : words) {
            int dot = w.indexOf('.');
            p.loud.add(new Key(Long.parseUnsignedLong(w.substring(0, dot), 16), Integer.parseInt(w.substring(dot + 1))));
        }
        p.early.addAll(early);
        p.interns = interns;
        return p.fixed();
    }

    /** The classes initialized early ({@link #early}), as words. */
    List<String> earlyWords() {
        return List.copyOf(early);
    }

    /** Before each run. */
    public void runStarts() {
        seen.clear();
        clocks.clear();
        shared.clear();
    }

    /**
     * The clocks, for a search that cuts a run at a state seen before ({@code vm.SeenStates}): whether a later access
     * is found to race depends on them, so two states with different clocks are not one state to such a search.
     * With them told, a cut run would have found nothing a run from the state seen first doesn't find. Places
     * touched only while there was one thread are left out: every later thread comes after all of that.
     *
     * <p>The counts are told by their order and not as numbers ({@link Ranks}). All that is ever done with a thread's
     * counts is to compare two of them, to take the greater, and to go on from the thread's own, which is the
     * greatest of them: so two states whose counts stand in the same order go on alike. Told as numbers they grow
     * with every write, and a loop that writes never came back to a state it had been in (found from the library's
     * side and by the speed side's measure: a search of such a loop did not end, and a timer's retry cost
     * twelve times the runs).
     */
    public void state(nz.rd.determino.interp.Digest d, Ranks ranks) {
        d.add(clocks.size());
        for (Map.Entry<Integer, int[]> e : clocks.entrySet()) {
            d.addUnordered(ranks.tell(d.apart().add(e.getKey()), e.getValue()));
        }
        d.add(shared.size());
        for (Key k : shared) {
            Seen s = seen.get(k);
            nz.rd.determino.interp.Digest one = d.apart().add(k.holder()).add(k.index()).add(s.writer).add(s.writer < 0 ? 0 : ranks.of(s.writer, s.writeEpoch));
            d.addUnordered(ranks.tell(ranks.tell(one, s.writeClock), s.readEpochs));
        }
    }

    /** The order of all the counts held: here, and in the clocks {@code heldElsewhere} (a class's initializer's). */
    public Ranks ranks(Iterable<int[]> heldElsewhere) {
        Ranks r = new Ranks();
        for (int[] c : clocks.values()) {
            r.holds(c);
        }
        for (Key k : shared) {
            Seen s = seen.get(k);
            r.holds(s.writeClock);
            r.holds(s.readEpochs);
            if (s.writer >= 0) {
                r.holds(s.writer, s.writeEpoch);
            }
        }
        for (int[] c : heldElsewhere) {
            r.holds(c);
        }
        return r;
    }

    /** For each thread, the counts of it that are held anywhere, in order: a count is told as its place among them. */
    public static final class Ranks {
        private final Map<Integer, java.util.TreeSet<Integer>> held = new HashMap<>();
        private final Map<Integer, Map<Integer, Integer>> rank = new HashMap<>();

        void holds(int[] clock) {
            for (int i = 0; clock != null && i < clock.length; i++) {
                holds(i, clock[i]);
            }
        }

        void holds(int thread, int count) {
            if (count != 0) {
                held.computeIfAbsent(thread, x -> new java.util.TreeSet<>()).add(count);
            }
        }

        /** 0 for none, else 1 for the least count of the thread that is held, and so on. */
        public int of(int thread, int count) {
            if (count == 0) {
                return 0;
            }
            return rank.computeIfAbsent(thread, t -> {
                Map<Integer, Integer> m = new HashMap<>();
                for (int c : held.get(t)) {
                    m.put(c, m.size() + 1);
                }
                return m;
            }).get(count);
        }

        /** A clock, each count by its rank. */
        public nz.rd.determino.interp.Digest tell(nz.rd.determino.interp.Digest d, int[] clock) {
            for (int i = 0; clock != null && i < clock.length; i++) {
                if (clock[i] != 0) {
                    d.add(i).add(of(i, clock[i]));
                }
            }
            return d.add(-1);
        }
    }

    /** Whether a run since the last call found a place loud that had been taken as quiet: the search must start again. */
    public boolean foundNewAndReset() {
        boolean f = foundNew;
        foundNew = false;
        return f;
    }
}
