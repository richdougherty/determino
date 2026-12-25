package nz.rd.determino.interp.cpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * POWER's storage, after the published stepwise model that the spec's corpus/power-operational notes (PO1 to PO65).
 * There is no memory: there are the writes made, an order among the writes to each place that only grows
 * (<em>coherence</em>), and for each thread the list of writes and barriers that have reached it (PO1, PO3). A write
 * reaches each other thread separately (PO12), so two threads can see two writes in opposite orders. A load reads
 * the newest write to its place in its thread's list (PO13).
 *
 * <p>Modelled: a store is put after the writes to its place in its thread's list (PO10). A write reaches a thread only
 * after every write to its place that the thread has, and with every barrier before it in its writer's list (PO12); a
 * barrier reaches a thread only after the writes its thread had seen when it was sent, or later ones to their places
 * (PO6, PO14, PO15). Two writes are put in order only if that closes no circle with the order already there and the
 * pairs that barriers part (PO11). A sync lets its thread go on once it is in every thread's list (PO16, PO39); an
 * lwsync at once (PO40).
 *
 * <p>Our reading:
 * <ul>
 * <li>When things travel. The published model has a step for each write and barrier reaching each thread. Here a
 *     write reaches a thread only when that thread is about to read its place (when a load is reached, and again when
 *     it finishes, if the program has not gone on with a value for it): one of the writes that can reach it then does,
 *     or none. Nothing else of the thread's can tell when a write reached it. A barrier travels with the first write
 *     that needs it somewhere, bringing what it needs there first; a sync goes to every thread when it is sent, since
 *     its thread does nothing until it has (PO39) and no other thread's step can tell that it had not been sent yet.
 * <li>Coherence points (PO17) are not kept. An atomic instruction (the published model has the reserving pair, PO44
 *     to PO48, taken here as one step that succeeds) puts every write so far to its place in one order, reads the
 *     last, writes directly after it, and every later write to the place comes after that. In the published model a
 *     store sent before and not yet at its coherence point may also come after the atomic write; here that is the run
 *     in which the store finishes later.
 * <li>Where the runtime hands over (start, join, class initialization) the receiving thread is brought everything the
 *     other has, by the steps above in an order that works.
 * <li>The heap itself holds, for each place, the newest write that has come into any list: what the machine's own
 *     code reads, and the value at the end once the threads have been joined.
 * </ul>
 * Left out: reservations lost to other writes and failing by themselves (PO47); eieio.
 */
public final class PropagatingStorage implements Storage {
    private static final class Write {
        final int thread;
        final Loc loc;
        final Object value;
        final long id;
        long reached; // threads, as bits
        boolean superseded;

        Write(int thread, Loc loc, Object value, long id) {
            this.thread = thread;
            this.loc = loc;
            this.value = value;
            this.id = id;
        }
    }

    private static final class Sent {
        final int thread;
        final boolean sync;
        /** PO6: what its thread had seen, as the newest write to each place (a later one to the place serves as well, PO15). */
        final List<Write> groupA;
        long reached;
        /** For each thread it is in: its place there, for the pairs it parts. */
        final Map<Integer, Object> in = new HashMap<>();

        Sent(int thread, boolean sync, List<Write> groupA) {
            this.thread = thread;
            this.sync = sync;
            this.groupA = groupA;
        }
    }

    private static final class Seen {
        /** The thread's own writes and barriers in the order sent, with the foreign barriers that reached it (PO12 asks only what is before a write here). */
        final List<Object> list = new ArrayList<>();
        final Map<Loc, Write> newest = new LinkedHashMap<>();
        Object lastBarrier;
        boolean ended;
    }

    private final List<Seen> threads = new ArrayList<>();
    private final Map<Loc, Write> first = new HashMap<>();
    private final Map<Loc, Write> floor = new HashMap<>();
    private final List<Write> writes = new ArrayList<>();
    /** Coherence, and coherence with the pairs that barriers part (PO11): a -> those directly after it. */
    private final Map<Object, Set<Object>> coherence = new HashMap<>();
    private final Map<Object, Set<Object>> order = new HashMap<>();
    private long ids;
    private boolean barriers;
    private final nz.rd.determino.interp.sched.Chooser chooser;

    public PropagatingStorage(nz.rd.determino.interp.sched.Chooser chooser) {
        this.chooser = chooser;
    }

    /**
     * A write is named by its thread and its number among that thread's writes, a barrier likewise, so that two runs
     * that reach the same state with the threads' steps in different orders give the same digest.
     */
    @Override
    public void state(nz.rd.determino.interp.Digest d) {
        Map<Object, Integer> names = new java.util.IdentityHashMap<>();
        Map<Integer, Integer> made = new HashMap<>();
        for (Write w : writes) {
            names.put(w, (w.thread + 2) * 100_000 + made.merge(w.thread, 1, Integer::sum));
        }
        for (Write w : first.values()) {
            names.putIfAbsent(w, 0); // the value before any write: told apart by its place
        }
        Map<Integer, Integer> sent = new HashMap<>();
        for (Seen s : threads) {
            for (Object o : s.list) {
                if (o instanceof Sent b && !names.containsKey(o)) {
                    names.put(o, -((b.thread + 2) * 100_000 + sent.merge(b.thread, 1, Integer::sum)));
                }
            }
        }
        for (Object o : List.copyOf(names.keySet())) {
            if (o instanceof Sent b) { // its places in the threads' lists, which the order is between
                b.in.forEach((thread, here) -> names.put(here, names.get(b) * 100 - thread));
            }
        }
        d.add(barriers).add(writes.size());
        for (Write w : writes) {
            d.addUnordered(d.apart().add(name(names, w)).value(w.loc.base).add(w.loc.index).add(w.loc.half).value(w.value).add(w.reached).add(w.superseded));
        }
        for (Write w : first.values()) {
            d.addUnordered(place(d.apart().add(9), names, w).value(w.value)); // memory may have a later one by now
        }
        // Of two writes to a place that nothing orders yet, which was made first: an atomic instruction orders them so.
        for (int i = 0; i < writes.size(); i++) {
            for (int j = i + 1; j < writes.size(); j++) {
                Write a = writes.get(i);
                Write b = writes.get(j);
                if (a.loc.equals(b.loc) && !reaches(coherence, a, b) && !reaches(coherence, b, a)) {
                    d.addUnordered(place(place(d.apart().add(17), names, a), names, b));
                }
            }
        }
        d.add(threads.size());
        for (Seen s : threads) {
            d.add(s.ended).add(s.list.size()).add(name(names, s.lastBarrier));
            for (Object o : s.list) {
                d.add(name(names, o));
                if (o instanceof Sent b) {
                    d.add(b.thread).add(b.sync).add(b.reached).add(b.groupA.size());
                    for (Write w : b.groupA) {
                        d.addUnordered(place(d.apart(), names, w));
                    }
                }
            }
            for (Write w : s.newest.values()) {
                d.addUnordered(place(d.apart().add(threads.indexOf(s)), names, w));
            }
        }
        for (Write w : floor.values()) {
            d.addUnordered(place(d.apart().add(7), names, w));
        }
        edges(coherence, 11, names, d);
        edges(order, 13, names, d);
    }

    /** A write's name with its place: the value before any write is told apart only by its place. */
    private static nz.rd.determino.interp.Digest place(nz.rd.determino.interp.Digest part, Map<Object, Integer> names, Object o) {
        if (o instanceof Write w) {
            return part.add(name(names, w)).value(w.loc.base).add(w.loc.index).add(w.loc.half);
        }
        return part.add(name(names, o));
    }

    private static int name(Map<Object, Integer> names, Object o) {
        Integer n = o == null ? null : names.get(o);
        return n == null ? -1 : n;
    }

    private static void edges(Map<Object, Set<Object>> graph, int kind, Map<Object, Integer> names, nz.rd.determino.interp.Digest d) {
        for (Map.Entry<Object, Set<Object>> e : graph.entrySet()) {
            for (Object to : e.getValue()) {
                d.addUnordered(place(place(d.apart().add(kind), names, e.getKey()), names, to));
            }
        }
    }

    private Seen seen(int thread) {
        while (threads.size() <= thread) {
            threads.add(new Seen());
        }
        return threads.get(thread);
    }

    /** The write that stands for the place's value before any write here: in every list from the start (PO5). */
    private Write first(Loc loc) {
        return first.computeIfAbsent(loc, l -> {
            Write w = new Write(-1, l, l.peek(), 0);
            w.reached = -1L;
            return w;
        });
    }

    private Write newest(int thread, Loc loc) {
        Write w = seen(thread).newest.get(loc);
        return w != null ? w : first(loc);
    }

    private static boolean reaches(Map<Object, Set<Object>> g, Object from, Object to) {
        if (from == to) {
            return true;
        }
        Set<Object> done = new HashSet<>();
        ArrayDeque<Object> todo = new ArrayDeque<>(List.of(from));
        while (!todo.isEmpty()) {
            for (Object next : g.getOrDefault(todo.pop(), Set.of())) {
                if (next == to) {
                    return true;
                }
                if (done.add(next)) {
                    todo.push(next);
                }
            }
        }
        return false;
    }

    private void edge(Map<Object, Set<Object>> g, Object a, Object b) {
        g.computeIfAbsent(a, k -> new HashSet<>()).add(b);
    }

    /** Puts {@code a} before {@code b} in coherence, if it is so already or that closes no circle (PO11). */
    private boolean before(Write a, Write b) {
        if (a == b) {
            return false;
        }
        if (reaches(coherence, a, b)) {
            return true;
        }
        if (reaches(order, b, a)) {
            return false;
        }
        edge(coherence, a, b);
        edge(order, a, b);
        return true;
    }

    /**
     * The write comes into the thread's list, as the thread's newest at its place. Into its own thread's list it comes
     * after the barriers there: those are the pairs of PO11, "w1 before a barrier, w2 after it, in the list of w2's
     * thread". A write that reaches another thread after a barrier there makes no pair: nothing made it wait for that
     * barrier, and it may already be before other writes, so an edge here could close a circle that nothing checks.
     * {@code order} has no circle only because every edge into it is either checked ({@link #before}) or goes to
     * something new that nothing comes after yet (a write just made, a barrier's place just made).
     */
    private void append(int thread, Write w) {
        Seen s = seen(thread);
        if (s.lastBarrier != null && w.thread == thread) {
            edge(order, s.lastBarrier, w);
        }
        Write old = s.newest.put(w.loc, w);
        w.reached |= 1L << thread;
        if (w.thread == thread) {
            s.list.add(w);
        }
        if (!coherence.containsKey(w) || coherence.get(w).isEmpty()) {
            w.loc.poke(w.value);
        }
        if (old != null) {
            supersede(old);
        }
    }

    /** A write that every thread still running has a later one for can go nowhere any more. */
    private void supersede(Write w) {
        for (int t = 0; t < threads.size(); t++) {
            if (!threads.get(t).ended && (w.reached >> t & 1) == 0 && !reaches(coherence, w, newest(t, w.loc))) {
                return;
            }
        }
        w.superseded = true;
    }

    private void append(int thread, Sent b) {
        Seen s = seen(thread);
        Object here = new Object();
        for (Write w : s.newest.values()) {
            edge(order, w, here);
        }
        if (s.lastBarrier != null) {
            edge(order, s.lastBarrier, here);
        }
        s.lastBarrier = here;
        b.in.put(thread, here);
        b.reached |= 1L << thread;
        s.list.add(b);
    }

    /** Whether the barrier may come into the thread's list (PO15); with {@code bring}, what is missing is brought first. */
    private boolean arrive(Sent b, int thread, boolean bring) {
        if ((b.reached >> thread & 1) != 0) {
            return true;
        }
        for (Write g : b.groupA) {
            boolean there = (g.reached >> thread & 1) != 0 || reaches(coherence, g, newest(thread, g.loc));
            if (!there && !(bring && bring(g, thread))) {
                return false;
            }
        }
        if (bring) {
            append(thread, b);
        }
        return true;
    }

    /**
     * The thread comes to have the write or a later one to its place: the write reaches it (PO12), or, where it cannot
     * come after what the thread has there, it is put before that (PO11). With no circle in {@code order} one of the
     * two can be done.
     */
    private boolean bring(Write w, int thread) {
        return arrive(w, thread, true, true) || (w.reached >> thread & 1) != 0 || before(w, newest(thread, w.loc));
    }

    /**
     * Whether the write may come into the thread's list (PO12); with {@code act} it does, and with {@code bring} the
     * barriers before it in its writer's list are brought with what they need. Without {@code bring} those barriers
     * must be able to come as things are.
     */
    private boolean arrive(Write w, int thread, boolean act, boolean bring) {
        if ((w.reached >> thread & 1) != 0) {
            return true;
        }
        Write has = newest(thread, w.loc);
        if (reaches(order, w, has)) {
            return reaches(coherence, w, has) && bring; // a later one is there: nothing to bring, and no step
        }
        List<Sent> barriers = new ArrayList<>();
        if (w.thread >= 0) {
            for (Object o : seen(w.thread).list) {
                if (o == w) {
                    break;
                }
                if (o instanceof Sent b && (b.reached >> thread & 1) == 0) {
                    barriers.add(b);
                }
            }
        }
        for (Sent b : barriers) {
            if (!arrive(b, thread, bring)) {
                return false;
            }
        }
        if (!act) {
            return true;
        }
        for (Sent b : barriers) {
            if ((b.reached >> thread & 1) == 0) {
                append(thread, b);
            }
        }
        if (!before(newest(thread, w.loc), w)) {
            return false;
        }
        append(thread, w);
        return true;
    }

    @Override
    public void write(int thread, Loc loc, Object value) {
        Write w = new Write(thread, loc, value, ++ids);
        writes.add(w);
        before(newest(thread, loc), w);
        Write f = floor.get(loc);
        if (f != null) {
            before(f, w);
        }
        append(thread, w);
    }

    /** Whether the write could come into the thread's list, with all that its barriers would bring first. */
    private boolean could(Write w, int thread, Set<Object> asked) {
        if ((w.reached >> thread & 1) != 0) {
            return true;
        }
        if (!asked.add(w) || reaches(order, w, newest(thread, w.loc))) {
            return false;
        }
        for (Object o : w.thread >= 0 ? seen(w.thread).list : List.of()) {
            if (o == w) {
                break;
            }
            if (o instanceof Sent b && (b.reached >> thread & 1) == 0) {
                for (Write g : b.groupA) {
                    if ((g.reached >> thread & 1) == 0 && !reaches(coherence, g, newest(thread, g.loc)) && !could(g, thread, asked)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    @Override
    public void arrives(int thread, Loc loc) {
        List<Write> can = new ArrayList<>();
        for (int i = writes.size() - 1; i >= 0; i--) {
            Write w = writes.get(i);
            if (!w.superseded && w.loc.equals(loc) && (w.reached >> thread & 1) == 0 && could(w, thread, new HashSet<>())) {
                can.add(w);
            }
        }
        if (can.isEmpty()) {
            return;
        }
        // The first choice is the write made last: a chooser that always takes the first keeps every thread up to date.
        int pick = chooser.choose("arrives", can.size() + 1);
        if (pick < can.size()) {
            arrive(can.get(pick), thread, true, true);
        }
    }

    @Override
    public Object read(int thread, Loc loc) {
        return first.containsKey(loc) ? newest(thread, loc).value : loc.peek();
    }

    @Override
    public Object atomic(int thread, Loc loc, UnaryOperator<Object> update) {
        // Every write to the place so far in one order: as it stands where that is settled, else by when they were made.
        Write last = first(loc);
        List<Write> here = new ArrayList<>();
        for (Write w : writes) {
            if (w.loc.equals(loc)) {
                here.add(w);
            }
        }
        for (int i = 0; i < here.size(); i++) {
            for (int j = i + 1; j < here.size(); j++) {
                if (!reaches(coherence, here.get(i), here.get(j)) && !before(here.get(i), here.get(j)) && !before(here.get(j), here.get(i))) {
                    throw new IllegalStateException("POWER storage: two writes to " + loc + " can be put in no order");
                }
            }
        }
        for (Write w : here) {
            last = reaches(coherence, last, w) ? w : last;
        }
        if (!arrive(last, thread, true, true) || newest(thread, loc) != last) {
            throw new IllegalStateException("POWER storage: the last write to " + loc + " cannot reach the thread of an atomic instruction");
        }
        Object old = last.value;
        Object value = update.apply(old);
        if (value != Memory.NO_WRITE) {
            write(thread, loc, value);
            floor.put(loc, newest(thread, loc));
        }
        return old;
    }

    @Override
    public Object barrier(int thread, Memory.Barrier kind) {
        if (kind == Memory.Barrier.ISYNC) {
            return kind; // nothing in the storage (PO42)
        }
        Sent b = new Sent(thread, kind == Memory.Barrier.FULL, new ArrayList<>(seen(thread).newest.values()));
        append(thread, b);
        barriers = true;
        return b;
    }

    @Override
    public boolean passed(Object barrier) {
        if (barrier instanceof Sent b && b.sync) {
            for (int t = 0; t < threads.size(); t++) {
                if (!threads.get(t).ended && !arrive(b, t, true)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public void pass(Object barrier) {
        if (!passed(barrier)) {
            throw new IllegalStateException("POWER storage: a sync cannot reach every thread");
        }
    }

    @Override
    public void observes(int thread, int of) {
        seen(thread);
        for (Write w : new ArrayList<>(seen(of).newest.values())) {
            if (!bring(w, thread)) {
                throw new IllegalStateException("POWER storage: a write to " + w.loc + " can neither reach a thread that is handed it nor be put before what that thread has");
            }
        }
    }

    @Override
    public void ended(int thread) {
        seen(thread).ended = true;
    }

    @Override
    public boolean readsOrderWrites() {
        return true;
    }

    /** With no barrier sent, a step at a place moves only writes to that place. Else, or for a step that finishes all: every place with a write that some running thread lacks. */
    @Override
    public List<Loc> behind(int thread, Loc loc) {
        List<Loc> out = new ArrayList<>();
        if (loc != null && !barriers) {
            return out;
        }
        for (Write w : writes) {
            for (int t = 0; t < threads.size() && !w.superseded; t++) {
                if (!threads.get(t).ended && (w.reached >> t & 1) == 0 && !out.contains(w.loc)) {
                    out.add(w.loc);
                }
            }
        }
        return out;
    }
}
