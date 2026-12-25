package nz.rd.determino.interp.cpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import nz.rd.determino.interp.sched.Chooser;

/**
 * A processor that finishes its memory accesses out of order, and a memory that is only memory.
 *
 * <p>Each thread has a <em>window</em>: the loads, stores and barriers it has reached and not finished, in program
 * order. A load finishes by reading (its thread's newest unfinished earlier store to the place, or else memory); a store
 * finishes by reaching memory. Each finish is a step of its own that the scheduler may take at any later moment.
 * Which accesses may finish before which earlier ones is the whole difference between processors: {@link Order}.
 * Nothing here knows the future, keeps the past, or gives writes times.
 *
 * <p>The value of an unfinished load is a {@link Late}. The program can move it and store it. When the program needs
 * the value itself, it gets what the load would read now, and goes on with it; the load still finishes later, and
 * must then read that same value, or the run is {@link Squashed}. (A real processor guesses the same way, and on a
 * wrong guess throws its work away and starts again from the load: a run that some other schedule gives.) No store
 * reaches memory while a load whose value its thread went on with before reaching it is unfinished, or while its own
 * value is unfinished: guesses are never shown to other threads, so no value can come to justify itself.
 *
 * <p>What a value rests on is its <em>dependency</em>: here a set of unfinished loads, kept as a number.
 *
 * <p>Left out, each a behaviour of real processors that this model does not show; nothing it shows is added by them:
 * an atomic instruction, and anything the runtime does by one (a monitor, park, starting a thread), finishes when
 * reached, with everything before it in its thread finished first, whatever its acquire and release marks say.
 */
public final class Core implements Memory {
    /** What may finish before what, for one processor. */
    public interface Order {
        String name();

        /** Whether a load may be left unfinished when reached. */
        boolean lateLoads();

        /** Whether {@code later} must wait until {@code earlier}, before it in its thread's program, has finished. */
        boolean waits(Op later, Op earlier);

        /** The barriers the processor has, each as the plain barriers it amounts to. */
        List<Barrier> parts(Barrier b);

        /** What the windows finish against. */
        default Storage storage(Chooser chooser) {
            return new FlatStorage();
        }
    }

    /**
     * x86-64: loads finish when reached; stores reach memory in program order; a locked instruction or MFENCE waits
     * for them all (the spec's x86.md).
     */
    public static final Order X86 = new Order() {
        @Override
        public String name() {
            return "x86-64 (stores finish late, in order)";
        }

        @Override
        public boolean lateLoads() {
            return false;
        }

        @Override
        public boolean waits(Op later, Op earlier) {
            return (later.isStore() || later.barrier == Barrier.FULL) && (earlier.isStore() || earlier.barrier == Barrier.FULL);
        }

        @Override
        public List<Barrier> parts(Barrier b) {
            if (b != Barrier.FULL) {
                throw new IllegalArgumentException(b + " is not an x86-64 barrier");
            }
            return List.of(b);
        }
    };

    /**
     * AArch64 and POWER: loads and stores to different places finish in any order unless something between them says
     * otherwise. In order stay: two accesses of one place (a load after a store of its own thread reads that store);
     * what a full barrier separates; loads before a load barrier and everything after it; stores before a store barrier
     * and stores after it; everything after an acquire load; a release store and everything before it; an acquire load
     * and release stores before it. (The spec's aarch64.md and power.md; the same pairs the published models order.)
     */
    private abstract static class Weak implements Order {
        @Override
        public boolean lateLoads() {
            return true;
        }

        @Override
        public boolean waits(Op later, Op earlier) {
            if (earlier.barrier != null) {
                return switch (earlier.barrier) {
                    case STORE -> later.isStore();
                    default -> true;
                };
            }
            if (later.barrier != null) {
                return switch (later.barrier) {
                    case FULL, LWSYNC -> true;
                    case LOAD -> earlier.isLoad();
                    case STORE -> earlier.isStore();
                    default -> false; // ISYNC waits for the loads that branches before it rest on: its dependency
                };
            }
            if (earlier.isLoad() && (earlier.load == LoadKind.ACQUIRE || earlier.load == LoadKind.WEAK_ACQUIRE)) {
                return true;
            }
            if (later.isStore() && later.store == StoreKind.RELEASE) {
                return true;
            }
            if (later.isLoad() && later.load == LoadKind.ACQUIRE && earlier.isStore() && earlier.store == StoreKind.RELEASE) {
                return true; // also of the same place: it reads the store from memory, not from the window
            }
            if (later.loc.overlaps(earlier.loc)) { // one variable, also where one access is a word of it and the other all of it
                if (later.isLoad() && later.load == LoadKind.RACY && earlier.isLoad() && earlier.load == LoadKind.RACY) {
                    return false; // two racing reads of one variable may see its writes in either order
                }
                return !(later.isLoad() && earlier.isStore()); // that load reads that store
            }
            return false;
        }
    }

    public static final Order AARCH64 = new Weak() {
        @Override
        public String name() {
            return "AArch64 (accesses finish late)";
        }

        @Override
        public List<Barrier> parts(Barrier b) {
            if (b == Barrier.LWSYNC || b == Barrier.ISYNC) {
                throw new IllegalArgumentException(b + " is not an AArch64 barrier");
            }
            return List.of(b);
        }
    };

    /** No processor: every barrier there is, and nothing ordered that a barrier or an acquire or release mark does not order. */
    public static final Order WEAKEST = new Weak() {
        @Override
        public String name() {
            return "weakest (only what is asked for is ordered)";
        }

        @Override
        public List<Barrier> parts(Barrier b) {
            return b == Barrier.LWSYNC ? List.of(Barrier.LOAD, Barrier.STORE) : List.of(b);
        }
    };

    public static final Order POWER = new Weak() {
        @Override
        public String name() {
            return "POWER (accesses finish late)";
        }

        @Override
        public List<Barrier> parts(Barrier b) {
            return switch (b) {
                case FULL, ISYNC -> List.of(b);
                // lwsync: loads before it against everything after, stores before it against stores after; not a store against a later load
                case LWSYNC -> List.of(Barrier.LOAD, Barrier.STORE);
                default -> throw new IllegalArgumentException(b + " is not a POWER barrier");
            };
        }
    };

    /**
     * POWER with its own storage (PropagatingStorage): a write reaches each thread separately. Not the default yet
     * (-Dinterp.power=storage): see cpu/AGENTS.md for what was checked and the fault that stands.
     */
    public static final Order POWER_STORAGE = new Weak() {
        @Override
        public String name() {
            return "POWER (accesses finish late; a write reaches each thread separately)";
        }

        @Override
        public List<Barrier> parts(Barrier b) {
            // sync and lwsync both wait for every access before them and hold back every access after them (PO23, PO27,
            // PO32). What tells them apart is in the storage: an lwsync does not wait for its thread's stores to reach
            // the other threads (PO39, PO40), so a store before it and a load after it are still not in order for them.
            return switch (b) {
                case FULL, LWSYNC, ISYNC -> List.of(b);
                default -> throw new IllegalArgumentException(b + " is not a POWER barrier");
            };
        }

        @Override
        public Storage storage(Chooser chooser) {
            return new PropagatingStorage(chooser);
        }
    };

    /** A load, a store or a barrier in a thread's window. */
    public static final class Op {
        final int thread;
        final long number;
        Loc loc;
        LoadKind load;
        StoreKind store;
        Barrier barrier;
        /** A store's value (perhaps a {@link Late}); a load's, once it has one. */
        Object value;
        /** A load whose value the program has gone on with. */
        boolean guessed;
        boolean finished;
        /** A barrier, once all before it has finished: what the storage gave for it. */
        Object sent;
        /** Tests the load's value must pass: the branches predicted on it. */
        List<Predicate<Object>> expect = List.of();
        /** What names those tests, for telling one state of the machine from another. */
        List<Object> expectKey = List.of();
        /** What must have finished first: for a store, the loads its address, its value and the branches before it rest on. */
        long dep;

        Op(int thread, long number) {
            this.thread = thread;
            this.number = number;
        }

        boolean isLoad() {
            return load != null;
        }

        boolean isStore() {
            return store != null;
        }
    }

    private static final class Thread {
        final List<Op> window = new ArrayList<>();
        /** The loads that the branches so far, and the addresses used so far, rest on. */
        long control;
    }

    private final Order order;
    private final Chooser chooser;
    private final Storage storage;
    private final List<Thread> threads = new ArrayList<>();
    private Predicate<Loc> unshared = loc -> false;
    private boolean concurrent;
    private long numbers;
    private long lastDep;
    private boolean mayStayLate;
    private int lateOneIn;

    /** Dependencies: number -> the loads, by op number ascending. 0 is none. */
    private final List<Op[]> sets = new ArrayList<>(List.of(new Op[][] {new Op[0]}));
    private final Map<List<Long>, Long> setNumbers = new HashMap<>();

    public Core(Order order, Chooser chooser) {
        this.order = order;
        this.chooser = chooser;
        this.storage = order.storage(chooser);
    }

    private Thread thread(int thread) {
        while (threads.size() <= thread) {
            threads.add(new Thread());
        }
        return threads.get(thread);
    }

    // ---- dependencies ----

    private long setOf(List<Op> loads) {
        if (loads.isEmpty()) {
            return 0;
        }
        List<Long> key = loads.stream().map(o -> o.number).toList();
        Long n = setNumbers.get(key);
        if (n == null) {
            n = (long) sets.size();
            sets.add(loads.toArray(new Op[0]));
            setNumbers.put(key, n);
        }
        return n;
    }

    @Override
    public long join(long a, long b) {
        if (a == b || b == 0) {
            return a == 0 ? 0 : unfinished(a);
        }
        if (a == 0) {
            return unfinished(b);
        }
        List<Op> all = new ArrayList<>();
        for (Op o : sets.get((int) a)) {
            if (!o.finished) {
                all.add(o);
            }
        }
        for (Op o : sets.get((int) b)) {
            if (!o.finished && !all.contains(o)) {
                all.add(o);
            }
        }
        all.sort((x, y) -> Long.compare(x.number, y.number));
        return setOf(all);
    }

    private long unfinished(long a) {
        Op[] set = sets.get((int) a);
        for (Op o : set) {
            if (o.finished) {
                return setOf(Arrays.stream(set).filter(x -> !x.finished).toList());
            }
        }
        return a;
    }

    private boolean allFinished(long dep) {
        for (Op o : sets.get((int) dep)) {
            if (!o.finished) {
                return false;
            }
        }
        return true;
    }

    // ---- the window ----

    /** Whether nothing unfinished before {@code op} in its thread's window holds it back. */
    private boolean mayFinish(Thread t, Op op) {
        if (op.isStore() && !allFinished(op.dep)) {
            return false;
        }
        for (Op earlier : t.window) {
            if (earlier == op) {
                return true;
            }
            if (!done(t, earlier) && order.waits(op, earlier)) {
                return false;
            }
        }
        throw new IllegalStateException();
    }

    /** A barrier has finished when everything it waits for has. */
    private boolean done(Thread t, Op op) {
        if (op.barrier == null || op.finished) {
            return op.finished;
        }
        if (!allFinished(op.dep)) {
            return false;
        }
        for (Op earlier : t.window) {
            if (earlier == op) {
                if (op.sent == null) {
                    op.sent = storage.barrier(op.thread, op.barrier);
                }
                return storage.passed(op.sent);
            }
            if (!done(t, earlier) && order.waits(op, earlier)) {
                return false;
            }
        }
        throw new IllegalStateException();
    }

    /** What a load reads now: its thread's newest unfinished store to the place before it, or else memory. */
    private Object reads(Thread t, Op load) {
        Object v = null;
        boolean own = false;
        for (Op o : t.window) {
            if (o == load) {
                break;
            }
            if (o.isStore() && !o.finished && o.loc.equals(load.loc)) {
                v = o.value;
                own = true;
            }
        }
        for (Op o : t.window) {
            if (o == load) {
                break;
            }
            if (o.isStore() && !o.finished && !o.loc.equals(load.loc) && o.loc.overlaps(load.loc)) {
                return readsOfWords(t, load);
            }
        }
        return own ? Late.value(v) : unshared.test(load.loc) ? load.loc.peek() : storage.read(load.thread, load.loc);
    }

    /**
     * The same, where the thread's unfinished stores and the load are not all of the same width (a long stored whole
     * through Unsafe and read as two words, say): the variable as memory has it, each store over it in order, and
     * then the part the load asks for.
     */
    private Object readsOfWords(Thread t, Op load) {
        Loc variable = load.loc.variable();
        Object whole = unshared.test(variable) ? variable.peek() : storage.read(load.thread, variable);
        for (Op o : t.window) {
            if (o == load) {
                break;
            }
            if (o.isStore() && !o.finished && o.loc.overlaps(load.loc)) {
                whole = o.loc.over(whole, Late.value(o.value));
            }
        }
        return load.loc.of(whole);
    }

    private void finish(Thread t, Op op) {
        if (op.isLoad()) {
            if (!op.guessed && !unshared.test(op.loc)) {
                storage.arrives(op.thread, op.loc);
            }
            Object v = reads(t, op);
            if (op.guessed && !same(v, op.value)) {
                throw new Squashed("a load of " + op.loc + " was taken as " + op.value + " and read " + v);
            }
            op.value = v;
            op.finished = true; // for a test that asks whether every load under a value has finished
            check(op, v);
        } else if (op.isStore()) {
            if (unshared.test(op.loc)) {
                op.loc.poke(Late.value(op.value));
            } else {
                storage.write(op.thread, op.loc, Late.value(op.value));
            }
        }
        op.finished = true;
        t.window.removeIf(o -> o.finished || (o.barrier != null && done(t, o) && (o.finished = true)));
    }

    private static void check(Op load, Object v) {
        for (Predicate<Object> test : load.expect) {
            if (!test.test(v)) {
                throw new Squashed("a branch was predicted on a load of " + load.loc + ", which read " + v);
            }
        }
    }

    /** A branch is predicted on an unfinished load: later stores of the thread wait for it, as after a guess. */
    void expect(Op load, Predicate<Object> test, Object... key) {
        List<Predicate<Object>> all = new ArrayList<>(load.expect);
        all.add(test);
        load.expect = all;
        List<Object> keys = new ArrayList<>(load.expectKey);
        keys.addAll(java.util.Arrays.asList(key));
        load.expectKey = keys;
        Thread t = threads.get(load.thread);
        t.control = join(t.control, setOf(List.of(load)));
    }

    private static boolean same(Object a, Object b) {
        return a == b || (a != null && !(a instanceof Loc.Holder) && a.equals(b));
    }

    /** Everything of the thread's finishes, in program order. */
    private void finishAll(int thread) {
        Thread t = thread(thread);
        while (!t.window.isEmpty()) {
            Op first = t.window.get(0);
            if (first.barrier != null) {
                storage.pass(first.sent != null ? first.sent : storage.barrier(thread, first.barrier));
                t.window.remove(0);
            } else {
                finish(t, first);
            }
        }
    }

    /** The value of an unfinished load, for a program that needs it now. */
    Object need(Op load) {
        if (!load.finished && !load.guessed && mayFinish(threads.get(load.thread), load)) {
            finish(threads.get(load.thread), load); // nothing holds it back: needing it now is its finishing now
            return load.value;
        }
        if (!load.finished && !load.guessed) {
            Thread t = threads.get(load.thread);
            load.value = reads(t, load);
            load.guessed = true;
            check(load, load.value);
            // Whatever the program does with the value, no later store of the thread is shown before the load has finished.
            t.control = join(t.control, setOf(List.of(load)));
        }
        return load.value;
    }

    // ---- Memory ----

    @Override
    public void mostlyFinishWhenReached(int oneIn) {
        lateOneIn = oneIn;
    }

    private boolean soon() {
        return lateOneIn > 0 && chooser.choose("late", lateOneIn) != lateOneIn - 1;
    }

    @Override
    public void nextLoadMayStayLate() {
        mayStayLate = true;
    }

    @Override
    public Object load(int thread, Loc loc, long addressDep, LoadKind kind) {
        lastDep = 0;
        boolean movable = mayStayLate;
        mayStayLate = false;
        if (!concurrent) {
            return loc.peek();
        }
        Thread t = thread(thread);
        t.control = join(t.control, addressDep);
        Op op = new Op(thread, ++numbers);
        op.loc = loc;
        op.load = kind;
        if (!unshared.test(loc)) {
            storage.arrives(thread, loc);
        }
        t.window.add(op);
        boolean now = mayFinish(t, op);
        // Where no other thread can tell when it finishes, or the processor never waits: now. Otherwise it is left to the
        // scheduler, which may finish it as its very next step.
        if (now && (!order.lateLoads() || unshared.test(loc) || soon())) {
            finish(t, op);
            return op.value;
        }
        if (!order.lateLoads()) {
            throw new IllegalStateException("a load that must finish when reached cannot: " + order.name());
        }
        lastDep = setOf(List.of(op));
        if (!movable) {
            return need(op); // the caller wants the value itself: the load is left unfinished all the same
        }
        Object in = loc.peek();
        return new Late(this, op, in instanceof Long || in instanceof Double);
    }

    @Override
    public long lastDep() {
        return lastDep;
    }

    @Override
    public void store(int thread, Loc loc, Object value, long addressDep, long dataDep, StoreKind kind) {
        if (!concurrent) {
            loc.poke(Late.value(value));
            return;
        }
        Thread t = thread(thread);
        t.control = join(t.control, addressDep);
        Op op = new Op(thread, ++numbers);
        op.loc = loc;
        op.store = kind;
        op.value = value;
        op.dep = join(t.control, dataDep);
        t.window.add(op);
        // Where no other thread can tell when it reaches memory, there is nothing to choose: as soon as it may.
        if (mayFinish(t, op) && (unshared.test(loc) || soon())) {
            finish(t, op);
        }
    }

    @Override
    public Object atomic(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, LoadKind load, StoreKind store) {
        lastDep = 0;
        if (concurrent) {
            finishAll(thread);
            if (!unshared.test(loc)) {
                return storage.atomic(thread, loc, update);
            }
        }
        Object old = loc.peek();
        Object w = update.apply(old);
        if (w != NO_WRITE) {
            loc.poke(w);
        }
        return old;
    }

    @Override
    public void barrier(int thread, Barrier b) {
        if (!concurrent) {
            return;
        }
        Thread t = thread(thread);
        if (!order.lateLoads()) {
            // Loads finish when reached, so one after the barrier can only wait by the barrier's waiting here.
            order.parts(b);
            finishAll(thread);
            return;
        }
        for (Barrier part : order.parts(b)) {
            if (t.window.isEmpty()) {
                storage.pass(storage.barrier(thread, part));
            } else {
                Op op = new Op(thread, ++numbers);
                op.barrier = part;
                op.dep = part == Barrier.ISYNC ? unfinished(t.control) : 0;
                t.window.add(op);
            }
        }
    }

    @Override
    public void branch(int thread, long dep) {
        if (concurrent) {
            Thread t = thread(thread);
            t.control = join(t.control, dep);
        }
    }

    @Override
    public long published(int thread) {
        if (concurrent) {
            finishAll(thread);
        }
        return thread + 1;
    }

    /** The stamp says whose: the storage brings the thread what that one has. */
    @Override
    public void observes(int thread, long stamp) {
        if (concurrent && stamp > 0) {
            storage.observes(thread, (int) stamp - 1);
        }
    }

    @Override
    public void ended(int thread) {
        storage.ended(thread);
    }

    @Override
    public void settle(int thread) {
        if (concurrent) {
            finishAll(thread);
        }
    }

    @Override
    public void held(java.util.function.Consumer<Object> into) {
        for (Thread t : threads) {
            for (Op op : t.window) {
                if (op.barrier == null) {
                    into.accept(op.loc.base);
                    into.accept(op.value instanceof Late l ? l.held() : op.value);
                }
            }
        }
    }

    @Override
    public void concurrent() {
        concurrent = true;
    }

    @Override
    public void unshared(Predicate<Loc> unshared) {
        this.unshared = unshared;
    }

    @Override
    public List<Pending> pending() {
        List<Pending> out = new ArrayList<>();
        for (Thread t : threads) {
            boolean sync = false; // its finishing may send a barrier that goes to every thread
            for (Op op : t.window) {
                sync |= op.barrier == Barrier.FULL;
            }
            for (Op op : t.window) {
                if (op.barrier == null && mayFinish(t, op)) {
                    boolean orders = storage.readsOrderWrites();
                    out.add(new Pending(op.thread, op.loc, op.isStore() || orders, op.number, orders, storage.behind(op.thread, sync ? null : op.loc)));
                }
            }
        }
        return out;
    }

    private Object lastFinished;

    @Override
    public Object lastFinished() {
        return lastFinished;
    }

    @Override
    public void runPending(int i) {
        Pending p = pending().get(i);
        Thread t = threads.get(p.thread());
        for (Op op : t.window) {
            if (op.number == p.number()) {
                finish(t, op);
                lastFinished = op.value instanceof Late late ? late.held() : op.value;
                return;
            }
        }
        throw new IllegalStateException();
    }

    @Override
    public List<Loc> buffered(int thread) {
        List<Loc> out = new ArrayList<>();
        for (Op op : thread(thread).window) {
            if (op.barrier == null) {
                out.add(op.loc);
            }
        }
        for (Loc l : storage.behind(thread, null)) {
            if (!out.contains(l)) {
                out.add(l);
            }
        }
        return out;
    }

    @Override
    public boolean hasPending(int thread) {
        return !thread(thread).window.isEmpty();
    }

    @Override
    public boolean storesOrdered() {
        return false;
    }

    /**
     * Finishing an access and a later step of its thread give the same state in either order, unless that step
     * touches the place (then their footprints say so) or finishes everything (then its footprint has every place in
     * the window).
     */
    @Override
    public boolean ownStepsDependOnThread() {
        return false;
    }

    @Override
    public boolean finishesLater() {
        return order.lateLoads() && !storage.readsOrderWrites();
    }

    @Override
    public boolean valuesMayBeLate() {
        return order.lateLoads();
    }

    @Override
    public boolean readsOrderWrites() {
        return storage.readsOrderWrites();
    }

    @Override
    public boolean readsOrder() {
        return !order.lateLoads();
    }

    @Override
    public String name() {
        return order.name();
    }

    // ---- state ----

    @Override
    public boolean hasState() {
        return true;
    }

    /**
     * Each thread's window and what its branches rest on. An access is named by its thread and its place in the
     * window, not by its number, which depends on the order the threads reached their accesses in.
     */
    @Override
    public void state(nz.rd.determino.interp.Digest d) {
        d.named("more than one thread").add(concurrent).named("threads").add(threads.size());
        d.in("storage");
        storage.state(d);
        d.out();
        int thread = 0;
        for (Thread t : threads) {
            d.in("thread", thread++);
            d.in("branches rest on");
            depState(t.control, d);
            d.out();
            d.named("accesses not finished").add(t.window.size());
            int at = 0;
            for (Op op : t.window) {
                d.in("access", at++);
                d.named("load").said(op.load, op.load == null ? -1 : op.load.ordinal());
                d.named("store").said(op.store, op.store == null ? -1 : op.store.ordinal());
                d.named("barrier").said(op.barrier, op.barrier == null ? -1 : op.barrier.ordinal());
                if (op.loc != null) {
                    d.named("holder").value(op.loc.base).named("index").add(op.loc.index).named("half").add(op.loc.half);
                }
                d.named("sent to memory").add(op.sent != null).named("went on with a guess").add(op.guessed);
                d.named("branches predicted on it").add(op.expectKey.size());
                d.in("predicted");
                for (Object k : op.expectKey) {
                    d.value(k);
                }
                d.out();
                if (op.isStore() || op.guessed) {
                    d.named("value").value(op.value);
                }
                d.in("rests on");
                depState(op.dep, d);
                d.out().out();
            }
            d.out();
        }
    }

    @Override
    public void depState(long dep, nz.rd.determino.interp.Digest d) {
        List<Op> loads = Arrays.stream(sets.get((int) dep)).filter(o -> !o.finished).toList();
        d.add(loads.size()); // first, so that what follows can be read in one way only
        for (Op o : loads) {
            d.add(o.thread).add(threads.get(o.thread).window.indexOf(o));
        }
    }

    /** An unfinished value: which load, or what it read. */
    void state(Op load, nz.rd.determino.interp.Digest d) {
        if (load.finished) {
            d.add(1).value(load.value);
        } else {
            d.add(2).add(load.thread).add(threads.get(load.thread).window.indexOf(load));
        }
    }
}
