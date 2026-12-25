package nz.rd.determino.litmus;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.litmus.LitmusProgram.Fence;
import nz.rd.determino.litmus.LitmusProgram.FenceOp;
import nz.rd.determino.litmus.LitmusProgram.Lock;
import nz.rd.determino.litmus.LitmusProgram.Mode;
import nz.rd.determino.litmus.LitmusProgram.Op;
import nz.rd.determino.litmus.LitmusProgram.Publish;
import nz.rd.determino.litmus.LitmusProgram.Read;
import nz.rd.determino.litmus.LitmusProgram.Swap;
import nz.rd.determino.litmus.LitmusProgram.Through;
import nz.rd.determino.litmus.LitmusProgram.Write;

/**
 * Which outcomes a memory model allows a {@link LitmusProgram}, from its published axioms: every choice of the write
 * each read returns (rf) and of each location's order of writes (co) that has none of the cycles the model forbids. It
 * shares nothing with determino's models, which run programs a step at a time, so where the two disagree one is wrong.
 *
 * <p>A swap is a read and a write with nothing between them in coherence order. The lock is a location of its own: to
 * enter is an acquiring swap that reads what the last to leave (or nobody) stored, to leave a release store.
 * The published reference is another, whose value is an object's number, and each object's field is one more: which of
 * them a read through the reference reads follows from what the reference held.
 *
 * <ul>
 *   <li>SEQUENTIAL: Lamport's; X86_64: TSO (Owens, Sarkar and Sewell); ARM64: the Arm ARM's external and internal
 *       visibility (Pulte et al., {@code aarch64.cat}); ARM32 and POWER: Alglave, Maranget and Tautschnig, "Herding
 *       cats", with POWER's one reservation. Each with the instructions HotSpot emits, written out again here.</li>
 *   <li>JMM: what no JVM may show ({@link Exec#jmm}). The JMM has no agreed axioms, so this is an upper bound: an outcome
 *       outside it is wrong; one inside may be missed. What it must reach is what the hardware does.</li>
 * </ul>
 */
final class Axioms {
    private Axioms() {}

    static Set<String> outcomes(LitmusProgram p, MemoryModel model) {
        return outcomes(p, model, false, false);
    }

    /**
     * @param lse for ARM64: a swap is one atomic instruction ({@code SWPAL} for a volatile one), not an exclusive pair
     * @param incoherent for the JMM: of two reads of a location by one thread, one of them plain, the later may return the older write
     */
    static Set<String> outcomes(LitmusProgram p, MemoryModel model, boolean lse, boolean incoherent) {
        Set<String> out = new TreeSet<>();
        Exec e = new Exec(p);
        e.choose(0, () -> {
            String o = e.outcome();
            if (!out.contains(o) && e.allowed(model, lse, incoherent)) {
                out.add(o);
            }
        });
        return out;
    }

    /** A relation on at most 64 events: {@code r[a]}'s bit {@code b}. */
    private static final class Rel {
        final long[] r;

        Rel(int n) {
            r = new long[n];
        }

        Rel(int n, BiPredicate<Integer, Integer> in) {
            this(n);
            for (int a = 0; a < n; a++) {
                for (int b = 0; b < n; b++) {
                    if (in.test(a, b)) {
                        r[a] |= 1L << b;
                    }
                }
            }
        }

        boolean has(int a, int b) {
            return (r[a] >>> b & 1) != 0;
        }

        Rel or(Rel... os) {
            Rel x = new Rel(r.length);
            for (int a = 0; a < r.length; a++) {
                x.r[a] = r[a];
                for (Rel o : os) {
                    x.r[a] |= o.r[a];
                }
            }
            return x;
        }

        Rel then(Rel o) {
            Rel x = new Rel(r.length);
            for (int a = 0; a < r.length; a++) {
                for (long m = r[a]; m != 0; m &= m - 1) {
                    x.r[a] |= o.r[Long.numberOfTrailingZeros(m)];
                }
            }
            return x;
        }

        Rel where(BiPredicate<Integer, Integer> in) {
            return new Rel(r.length, (a, b) -> has(a, b) && in.test(a, b));
        }

        Rel plus() {
            Rel x = or();
            for (int k = 0; k < r.length; k++) {
                for (int a = 0; a < r.length; a++) {
                    if (x.has(a, k)) {
                        x.r[a] |= x.r[k];
                    }
                }
            }
            return x;
        }

        /** Reflexive. */
        Rel maybe() {
            Rel x = or();
            for (int a = 0; a < r.length; a++) {
                x.r[a] |= 1L << a;
            }
            return x;
        }

        Rel star() {
            return plus().maybe();
        }

        boolean irreflexive() {
            for (int a = 0; a < r.length; a++) {
                if (has(a, a)) {
                    return false;
                }
            }
            return true;
        }

        boolean acyclic() {
            return plus().irreflexive();
        }

        boolean same(Rel o) {
            return java.util.Arrays.equals(r, o.r);
        }
    }

    /** One candidate execution at a time: the program's events, and the current choice of rf and co. */
    private static final class Exec {
        final LitmusProgram p;
        final int n;
        /** The program's, the lock, the reference (null is 0, the k-th object made k), and each object's field after it. */
        final int locations;

        final int lock;
        final int reference;
        /** The program's threads, publishing and reading through the reference in two operations each. */
        final List<List<Object>> threads = new ArrayList<>();
        /** The number of the object each field's or reference's store is about. */
        final int[] object;
        final int[] thread;
        final int[] at;
        final int[] loc;
        final Object[] op;
        final boolean[] isRead;
        final Mode[] mode;
        /** Which read of its thread each is; and the event of each thread's reads. */
        final List<List<Integer>> readsOf = new ArrayList<>();
        final List<Integer> reads = new ArrayList<>();
        /** The reads the outcome shows: all but the lock's. */
        final List<Integer> returned = new ArrayList<>();
        final int[] rfOf;
        final int[] value;
        final boolean[] exists;
        final int[] coAt;

        /** Events 0 to locations-1 are the initial writes. */
        Exec(LitmusProgram p) {
            this.p = p;
            int objects = 0;
            for (List<Op> t : p.threads()) {
                List<Object> ops = new ArrayList<>();
                for (Op o : t) {
                    if (o instanceof Publish x) {
                        objects++;
                        ops.add(new Make(objects, x.constant()));
                        ops.add(new Refer(objects, x.mode()));
                    } else {
                        ops.add(o);
                        if (o instanceof Through) {
                            ops.add(FIELD);
                        }
                    }
                }
                threads.add(ops);
            }
            lock = p.locations();
            reference = lock + 1;
            locations = reference + 1 + objects;
            int count = locations;
            for (List<Object> t : threads) {
                for (Object o : t) {
                    count += o instanceof FenceOp ? 0 : swaps(o) ? 2 : 1;
                }
            }
            n = count;
            thread = new int[n];
            at = new int[n];
            loc = new int[n];
            op = new Object[n];
            object = new int[n];
            isRead = new boolean[n];
            mode = new Mode[n];
            java.util.Arrays.fill(mode, Mode.PLAIN);
            rfOf = new int[n];
            value = new int[n];
            exists = new boolean[n];
            coAt = new int[n];
            int e = 0;
            for (; e < locations; e++) {
                thread[e] = -1;
                loc[e] = e;
            }
            for (int t = 0; t < threads.size(); t++) {
                readsOf.add(new ArrayList<>());
                for (int i = 0; i < threads.get(t).size(); i++) {
                    Object o = threads.get(t).get(i);
                    if (o instanceof FenceOp) {
                        continue;
                    }
                    boolean returns = o instanceof Read || o instanceof Swap || o == FIELD;
                    if (returns || swaps(o) || o instanceof Through) {
                        if (returns) {
                            readsOf.get(t).add(e);
                            returned.add(e);
                        }
                        reads.add(e);
                        event(e++, t, i, o, true);
                    }
                    if (!(o instanceof Read || o instanceof Through || o == FIELD)) {
                        event(e++, t, i, o, false);
                    }
                }
            }
        }

        /** An object's making: its field's store, and with a final field the barrier at the constructor's end. */
        private record Make(int object, int constant) {}

        private record Refer(int object, Mode mode) {}

        /** The load of the field through the reference the operation before it loaded. */
        private static final Object FIELD = "field";

        private static boolean swaps(Object o) {
            return o instanceof Swap || o instanceof Lock l && l.enter();
        }

        private void event(int e, int t, int i, Object o, boolean read) {
            thread[e] = t;
            at[e] = i;
            op[e] = o;
            isRead[e] = read;
            switch (o) {
                case Read r -> {
                    loc[e] = r.loc();
                    mode[e] = r.mode();
                }
                case Write w -> {
                    loc[e] = w.loc();
                    mode[e] = w.mode();
                }
                case Swap x -> {
                    loc[e] = x.loc();
                    mode[e] = x.mode() == Mode.VOLATILE || x.mode() == (read ? Mode.ACQUIRE : Mode.RELEASE) ? x.mode() : Mode.PLAIN;
                }
                case Lock l -> {
                    loc[e] = lock;
                    mode[e] = l.enter() ? read ? Mode.ACQUIRE : Mode.PLAIN : Mode.RELEASE;
                }
                case Make m -> {
                    loc[e] = reference + m.object();
                    value[e] = m.constant();
                }
                case Refer f -> {
                    loc[e] = reference;
                    mode[e] = f.mode();
                    value[e] = f.object();
                }
                case Through x -> {
                    loc[e] = reference;
                    mode[e] = x.mode();
                }
                default -> loc[e] = -1; // The field: of which object, the reference says.
            }
        }

        boolean read(int e) {
            return isRead[e];
        }

        boolean write(int e) {
            return !isRead[e];
        }

        Mode mode(int e) {
            return mode[e];
        }

        /** Every rf, then every co. */
        void choose(int i, Runnable check) {
            if (i == reads.size()) {
                if (values()) {
                    order(0, check);
                }
                return;
            }
            int r = reads.get(i);
            for (int w = 0; w < n; w++) {
                if (write(w) && (loc[w] == loc[r] || op[r] == FIELD && loc[w] > reference) && !(op[r] instanceof Lock && op[w] instanceof Lock l && l.enter())) {
                    rfOf[r] = w;
                    choose(i + 1, check);
                }
            }
        }

        /** What each read returns and which guarded writes happen; false if a value depends on itself, or a read is from a write that doesn't happen. */
        private boolean values() {
            boolean[] known = new boolean[n];
            for (int e = 0; e < locations; e++) {
                known[e] = true;
                exists[e] = true;
                value[e] = 0;
            }
            for (int round = 0; round < n; round++) {
                for (int e = locations; e < n; e++) {
                    if (known[e]) {
                        continue;
                    }
                    if (op[e] instanceof Write w) {
                        int d = w.data() >= 0 ? readsOf.get(thread[e]).get(w.data()) : -1;
                        int g = w.guard() >= 0 ? readsOf.get(thread[e]).get(w.guard()) : -1;
                        if ((d < 0 || known[d]) && (g < 0 || known[g])) {
                            known[e] = true;
                            value[e] = d >= 0 ? value[d] : w.constant();
                            exists[e] = g < 0 || value[g] == w.guardValue();
                        }
                    } else if (write(e)) { // A lock's, or a swap's: right after its read.
                        if (!(op[e] instanceof Swap x)) {
                            known[e] = exists[e] = true; // A lock's, an object's or a reference's: its value is set.
                        } else if (known[e - 1]) {
                            known[e] = true;
                            value[e] = x.constant();
                            exists[e] = x.expected() < 0 || value[e - 1] == x.expected();
                        }
                    } else if (op[e] == FIELD) {
                        if (known[e - 1] && value[e - 1] == 0) {
                            known[e] = true;
                            exists[e] = false;
                            value[e] = -1;
                            if (rfOf[e] != reference + 1) {
                                return false; // Nothing is read: one choice of what from is enough.
                            }
                        } else if (known[e - 1] && known[rfOf[e]]) {
                            loc[e] = reference + value[e - 1];
                            if (loc[rfOf[e]] != loc[e]) {
                                return false;
                            }
                            known[e] = exists[e] = true;
                            value[e] = value[rfOf[e]];
                        }
                    } else if (known[rfOf[e]]) {
                        known[e] = true;
                        exists[e] = true;
                        value[e] = value[rfOf[e]];
                    }
                }
            }
            for (int e = 0; e < n; e++) {
                if (!known[e] || read(e) && exists[e] && !exists[rfOf[e]]) {
                    return false;
                }
            }
            return true;
        }

        private void order(int l, Runnable check) {
            if (l == locations) {
                check.run();
                return;
            }
            List<Integer> ws = new ArrayList<>();
            for (int e = locations; e < n; e++) {
                if (write(e) && loc[e] == l && exists[e]) {
                    ws.add(e);
                }
            }
            coAt[l] = 0;
            permute(ws, 0, () -> order(l + 1, check));
        }

        private void permute(List<Integer> ws, int i, Runnable then) {
            if (i == ws.size()) {
                for (int k = 0; k < ws.size(); k++) {
                    coAt[ws.get(k)] = k + 1;
                }
                then.run();
                return;
            }
            for (int k = i; k < ws.size(); k++) {
                int w = ws.get(k);
                if (ws.subList(i, ws.size()).stream().anyMatch(e -> e < w && thread[e] == thread[w])) {
                    continue; // A thread's own writes of a location are in its order, in every model.
                }
                java.util.Collections.swap(ws, i, k);
                permute(ws, i + 1, then);
                java.util.Collections.swap(ws, i, k);
            }
        }

        String outcome() {
            StringBuilder b = new StringBuilder();
            for (int r : returned) {
                b.append(value[r]).append(' ');
            }
            for (int l = 0; l < p.locations(); l++) {
                int last = l;
                for (int e = 0; e < n; e++) {
                    if (write(e) && loc[e] == l && exists[e] && coAt[e] > coAt[last]) {
                        last = e;
                    }
                }
                b.append(l > 0 ? " " : "").append(value[last]);
            }
            return b.toString();
        }

        // ---- the relations ----

        private Rel rel(BiPredicate<Integer, Integer> in) {
            return new Rel(n, (a, b) -> exists[a] && exists[b] && in.test(a, b));
        }

        private boolean po(int a, int b) {
            return thread[a] >= 0 && thread[a] == thread[b] && (at[a] < at[b] || at[a] == at[b] && a < b);
        }

        private boolean same(int a, int b) {
            return thread[a] >= 0 && thread[a] == thread[b];
        }

        /** a, a fence of one of {@code kinds}, b. */
        private boolean across(int a, int b, Fence... kinds) {
            if (po(a, b)) {
                for (int i = at[a] + 1; i < at[b]; i++) {
                    if (threads.get(thread[a]).get(i) instanceof FenceOp f && List.of(kinds).contains(f.fence())) {
                        return true;
                    }
                }
            }
            return false;
        }

        private enum Barrier { FULL, LIGHT, STORE_STORE, ISYNC }

        /** A barrier around an access of the program's: {@code place} 2i before the i-th operation, 2i + 1 after it. */
        private record Placed(int thread, int place, Barrier kind) {}

        /** What HotSpot puts around accesses, and for fences, on x86-64, ARMv7 and POWER. (ARMv8's are in the accesses.) */
        private List<Placed> barriers(MemoryModel m) {
            boolean x86 = m == MemoryModel.X86_64, power = m == MemoryModel.POWER;
            List<Placed> out = new ArrayList<>();
            for (int t = 0; t < threads.size(); t++) {
                for (int i = 0; i < threads.get(t).size(); i++) {
                    Barrier before = null, after = null;
                    switch (threads.get(t).get(i)) {
                        case FenceOp f -> before = f.fence() == Fence.FULL ? Barrier.FULL
                                : x86 ? null : power ? Barrier.LIGHT : f.fence() == Fence.STORE_STORE ? Barrier.STORE_STORE : Barrier.FULL;
                        case Read r -> {
                            before = power && r.mode() == Mode.VOLATILE ? Barrier.FULL : null;
                            after = x86 || !ordered(r.mode()) ? null : power ? Barrier.ISYNC : Barrier.FULL;
                        }
                        case Write w -> {
                            if (happens(t, i)) {
                                before = x86 || !ordered(w.mode()) ? null : power ? Barrier.LIGHT : Barrier.FULL;
                                after = w.mode() == Mode.VOLATILE && !power ? Barrier.FULL : null;
                            }
                        }
                        case Swap x -> {
                            before = x86 ? Barrier.FULL : x.mode() == Mode.ACQUIRE ? null
                                    : power && x.mode() == Mode.RELEASE ? Barrier.LIGHT : Barrier.FULL;
                            after = x86 ? Barrier.FULL : x.mode() == Mode.RELEASE ? null : power ? Barrier.ISYNC : Barrier.FULL;
                        }
                        case Make x -> after = !p.finals() || x86 ? null : power ? Barrier.LIGHT : Barrier.STORE_STORE;
                        case Refer x -> {
                            before = x86 || !ordered(x.mode()) ? null : power ? Barrier.LIGHT : Barrier.FULL;
                            after = x.mode() == Mode.VOLATILE && !power ? Barrier.FULL : null;
                        }
                        case Through x -> {
                            before = power && x.mode() == Mode.VOLATILE ? Barrier.FULL : null;
                            after = x86 || !ordered(x.mode()) ? null : power ? Barrier.ISYNC : Barrier.FULL;
                        }
                        case Lock l -> {
                            before = x86 ? Barrier.FULL : l.enter() ? null : power ? Barrier.LIGHT : Barrier.FULL;
                            after = x86 ? Barrier.FULL : !l.enter() ? null : power ? Barrier.ISYNC : Barrier.FULL;
                        }
                        default -> { }
                    }
                    if (before != null) {
                        out.add(new Placed(t, 2 * i, before));
                    }
                    if (after != null) {
                        out.add(new Placed(t, 2 * i + 1, after));
                    }
                }
            }
            return out;
        }

        private static boolean ordered(Mode m) {
            return m != Mode.PLAIN && m != Mode.OPAQUE;
        }

        private Rel around(List<Placed> barriers, Barrier kind) {
            return rel((a, b) -> po(a, b) && barriers.stream().anyMatch(
                    x -> x.kind() == kind && x.thread() == thread[a] && x.place() > 2 * at[a] && x.place() <= 2 * at[b]));
        }

        private boolean happens(int t, int i) {
            for (int e = locations; e < n; e++) {
                if (thread[e] == t && at[e] == i) {
                    return exists[e];
                }
            }
            return true;
        }

        private boolean data(int a, int b) {
            return same(a, b) && op[b] instanceof Write w && w.data() >= 0 && readsOf.get(thread[b]).get(w.data()) == a;
        }

        /** a loads the reference, b the field through it. */
        private boolean address(int a, int b) {
            return b == a + 1 && op[b] == FIELD && op[a] instanceof Through;
        }

        /** b comes after a branch on a. */
        private boolean control(int a, int b) {
            if (!same(a, b) || !read(a)) {
                return false;
            }
            if (op[a] instanceof Through) {
                return at[b] > at[a] + 1; // Whether it was null.
            }
            for (int i = 0; i <= at[b]; i++) {
                if (threads.get(thread[b]).get(i) instanceof Write w && w.guard() >= 0
                        && readsOf.get(thread[b]).get(w.guard()) == a) {
                    return true;
                }
            }
            return false;
        }

        private Rel rf() {
            return rel((a, b) -> read(b) && rfOf[b] == a);
        }

        private Rel co() {
            return rel((a, b) -> write(a) && write(b) && loc[a] == loc[b] && coAt[a] < coAt[b]);
        }

        private Rel fr() {
            return rel((a, b) -> read(a) && write(b) && loc[a] == loc[b] && coAt[rfOf[a]] < coAt[b]);
        }

        private Rel external(Rel r) {
            return r.where((a, b) -> !same(a, b));
        }

        boolean allowed(MemoryModel m, boolean lse, boolean incoherent) {
            Rel rf = rf(), co = co(), fr = fr();
            Rel poLoc = rel((a, b) -> po(a, b) && loc[a] == loc[b]);
            Rel rmw = rel((a, b) -> b == a + 1 && read(a) && write(b) && op[a] == op[b] && po(a, b));
            Rel ordered = !incoherent ? poLoc
                    : poLoc.where((a, b) -> write(a) || write(b) || mode(a) != Mode.PLAIN && mode(b) != Mode.PLAIN);
            if (!ordered.or(rf, co, fr).acyclic()
                    || !fr.then(co).where(rmw::has).same(new Rel(n))) {
                return false; // Each location is sequentially consistent by itself, and a swap atomic, in every model.
            }
            return switch (m) {
                case SEQUENTIAL -> rel(this::po).or(rf, co, fr).acyclic();
                case X86_64 -> x86(rf, co, fr);
                case ARM64 -> arm64(rf, co, fr, rmw, lse);
                case ARM32, POWER -> cats(m == MemoryModel.POWER, rf, co, fr, poLoc, rmw);
                case JMM -> jmm(rf, co, fr);
            };
        }

        /** TSO: all but store-load is kept; a full fence, and the locked instruction after a volatile store, keep that. */
        private boolean x86(Rel rf, Rel co, Rel fr) {
            Rel ppo = rel((a, b) -> po(a, b) && (read(a) || write(b)));
            return ppo.or(around(barriers(MemoryModel.X86_64), Barrier.FULL), external(rf), co, fr).acyclic();
        }

        /**
         * What JDK 21 and 25 were seen to compile (ReleaseProbe on an M4; C2's code, dumped). Acquire and volatile loads are LDAR.
         * A volatile store is an STLR and a releasing swap an STLXR or CASL, but a setRelease is a barrier and an STR: after what is
         * before it, and that is all. An acquiring swap is an LDXR or CASL, then a barrier: before what is after it, and no LDAR.
         * A release fence is a DMB ISH.
         */
        private boolean arm64(Rel rf, Rel co, Rel fr, Rel rmw, boolean lse) {
            BiPredicate<Integer, Integer> a = (x, y) -> read(x) && (mode(x) == Mode.ACQUIRE || mode(x) == Mode.VOLATILE);
            BiPredicate<Integer, Integer> l = (x, y) -> thread[x] >= 0 && write(x) && (mode(x) == Mode.RELEASE || mode(x) == Mode.VOLATILE);
            BiPredicate<Integer, Integer> swaps = (x, y) -> threads.get(thread[x]).get(at[x]) instanceof Swap; // Also one that fails.
            BiPredicate<Integer, Integer> stlr = (x, y) -> l.test(x, y) && (mode(x) == Mode.VOLATILE || swaps.test(x, x));
            BiPredicate<Integer, Integer> ldar = (x, y) -> a.test(x, y) && (mode(x) == Mode.VOLATILE || !swaps.test(x, x));
            Rel data = rel(this::data), control = rel((x, y) -> control(x, y) && write(y));
            Rel address = rel(this::address), rfi = rf.where(this::same), coi = co.where(this::same);
            Rel dob = data.or(address, control, data.then(rfi), data.or(control).then(coi));
            Rel bob = rel((x, y) -> across(x, y, Fence.FULL, Fence.RELEASE)
                    || read(x) && across(x, y, Fence.ACQUIRE, Fence.LOAD_LOAD)
                    || write(x) && write(y) && (across(x, y, Fence.STORE_STORE) || acrossMaking(x, y))
                    || po(x, y) && (a.test(x, y) || l.test(y, x) || stlr.test(x, y) && ldar.test(y, x)));
            if (lse) { // [range([A]; amo; [L])]; po: the store of an acquiring and releasing atomic too comes before what follows.
                bob = bob.or(rel((x, y) -> po(x, y) && x > 0 && rmw.has(x - 1, x) && a.test(x - 1, x - 1) && l.test(x, x)));
            }
            Rel aob = rmw.or(rfi.where((x, y) -> ldar.test(y, y) && x > 0 && rmw.has(x - 1, x)));
            return dob.or(aob, bob, external(rf), external(co), external(fr)).acyclic();
        }

        /** Whether a constructor with a final field ends between them. */
        private boolean acrossMaking(int a, int b) {
            return p.finals() && po(a, b) && threads.get(thread[a]).subList(at[a], at[b]).stream().anyMatch(o -> o instanceof Make);
        }

        /** Not multi-copy atomic: ARMv7 with DMBs, POWER with sync, lwsync and twi; isync, where HotSpot puts them. */
        private boolean cats(boolean power, Rel rf, Rel co, Rel fr, Rel poLoc, Rel rmw) {
            List<Placed> barriers = barriers(power ? MemoryModel.POWER : MemoryModel.ARM32);
            Rel full = around(barriers, Barrier.FULL);
            Rel light = power ? around(barriers, Barrier.LIGHT).where((a, b) -> read(a) || write(b))
                    : around(barriers, Barrier.STORE_STORE).where((a, b) -> write(a) && write(b));
            Rel address = rel(this::address), data = rel(this::data), control = rel(this::control).where((a, b) -> po(a, b));
            // An isync holds back what follows it only for a load that a branch before it depends on: the acquiring one's own
            // (ld; twi; isync), or a swap's or a lock's (stwcx.; bne; isync), and no plain load before that.
            Rel isync = rel((a, b) -> read(a) && po(a, b) && at[b] > at[a] && barriers.stream().anyMatch(
                    x -> x.kind() == Barrier.ISYNC && x.thread() == thread[a] && x.place() == 2 * at[a] + 1));
            Rel rfe = external(rf), fre = external(fr), coe = external(co), rfi = rf.where(this::same);
            Rel rdw = fre.then(rfe).where((a, b) -> poLoc.has(a, b)), detour = coe.then(rfe).where((a, b) -> poLoc.has(a, b));
            data = data.or(rmw, address); // The store-conditional follows its load.
            control = control.or(address.then(rel(this::po)));
            // POWER has one reservation: a load-and-reserve waits for the earlier ones (the stepwise model's; not in herd7's).
            Rel reserves = rel((a, b) -> power && po(a, b) && a + 1 < n && b + 1 < n && rmw.has(a, a + 1) && rmw.has(b, b + 1));
            Rel ii = data.or(rdw, rfi, reserves), ci = isync.or(detour), ic = new Rel(n), cc = power ? data.or(poLoc, control) : data.or(control);
            Rel ii0 = ii, ci0 = ci, cc0 = cc;
            while (true) {
                Rel ii1 = ii0.or(ci, ic.then(ci), ii.then(ii)), ic1 = ic.or(ii, cc, ic.then(cc), ii.then(ic));
                Rel ci1 = ci0.or(ci.then(ii), cc.then(ci)), cc1 = cc0.or(ci, ci.then(ic), cc.then(cc));
                boolean done = ii1.same(ii) && ic1.same(ic) && ci1.same(ci) && cc1.same(cc);
                ii = ii1;
                ic = ic1;
                ci = ci1;
                cc = cc1;
                if (done) {
                    break;
                }
            }
            Rel ppo = ii.where((a, b) -> read(a) && read(b)).or(ic.where((a, b) -> read(a) && write(b)));
            Rel fence = full.or(light);
            Rel hb = ppo.or(fence, rfe);
            if (!hb.acyclic()) {
                return false;
            }
            Rel hbs = hb.star(), com = rf.or(co, fr);
            Rel base = rfe.maybe().then(fence).then(hbs);
            Rel prop = base.where((a, b) -> write(a) && write(b)).or(com.star().then(base.star()).then(full).then(hbs));
            return fre.then(prop).then(hbs).irreflexive() && co.or(prop).acyclic();
        }

        /**
         * What the JMM and the {@code VarHandle} modes rule out whatever the JVM: a read of a write that comes after it, or
         * that another replaced before it (by happens-before: a volatile write comes before each volatile read after it in the
         * order of all such accesses, 17.4.4, also one that returns a later write); a cycle of reads-from and what dependencies, acquires,
         * releases and fences keep in order (no load buffering through them, no value out of thin air); volatile accesses
         * and full fences without one order for all.
         */
        private boolean jmm(Rel rf, Rel co, Rel fr) {
            BiPredicate<Integer, Integer> acquires = (r, x) -> mode(r) == Mode.ACQUIRE || mode(r) == Mode.VOLATILE;
            BiPredicate<Integer, Integer> releases = (w, x) -> mode(w) == Mode.RELEASE || mode(w) == Mode.VOLATILE;
            Rel po = rel(this::po);
            // From the release (the store, or whatever precedes the fence before it) to the acquire (likewise).
            Rel out = rel((a, w) -> write(w) && (a == w && releases.test(w, w)
                    || across(a, w, Fence.RELEASE, Fence.FULL, Fence.STORE_STORE)));
            Rel in = rel((r, b) -> read(r) && (r == b && acquires.test(r, r)
                    || across(r, b, Fence.ACQUIRE, Fence.FULL, Fence.LOAD_LOAD)));
            BiPredicate<Integer, Integer> volatiles = (w, r) -> mode(w) == Mode.VOLATILE && mode(r) == Mode.VOLATILE;
            Rel after = co.then(rf).where(volatiles);
            Rel hb = po.or(out.then(rf).then(in), after, rel((a, b) -> thread[a] < 0 && thread[b] >= 0)).plus();
            if (!hb.irreflexive() || !hb.then(rf).irreflexive() || !hb.or(co).where((a, b) -> write(a) && write(b) && loc[a] == loc[b]).acyclic()) {
                return false;
            }
            for (int r : reads) {
                if (exists[r] && op[r] == FIELD && p.finals() && thread[rfOf[r]] < 0) {
                    return false; // A final field of a properly published object.
                }
                for (int w = 0; w < n; w++) {
                    if (exists[w] && write(w) && loc[w] == loc[r] && exists[r] && hb.has(rfOf[r], w) && hb.has(w, r)) {
                        return false;
                    }
                }
            }
            Rel kept = rel((a, b) -> data(a, b) || control(a, b) && write(b)
                    || po(a, b) && (read(a) && acquires.test(a, a) || write(b) && releases.test(b, b))
                    || across(a, b, Fence.FULL)
                    || read(a) && across(a, b, Fence.ACQUIRE)
                    || write(b) && across(a, b, Fence.RELEASE));
            if (!kept.or(rf).acyclic()) {
                return false;
            }
            return volatiles(rf, co, fr, po);
        }

        /** One order for volatile accesses and full fences: node n + k is the program's k-th full fence. */
        private boolean volatiles(Rel rf, Rel co, Rel fr, Rel po) {
            List<int[]> fences = new ArrayList<>();
            for (int t = 0; t < threads.size(); t++) {
                for (int i = 0; i < threads.get(t).size(); i++) {
                    if (threads.get(t).get(i) instanceof FenceOp f && f.fence() == Fence.FULL) {
                        fences.add(new int[] {t, i});
                    }
                }
            }
            Rel com = rf.or(co, fr).plus();
            int all = n + fences.size();
            Rel s = new Rel(all, (a, b) -> {
                if (a < n && b < n) {
                    return exists[a] && exists[b] && mode(a) == Mode.VOLATILE && mode(b) == Mode.VOLATILE && (po.has(a, b) || com.has(a, b));
                }
                if (a >= n && b >= n) {
                    int[] f = fences.get(a - n), g = fences.get(b - n);
                    if (f[0] == g[0]) {
                        return f[1] < g[1];
                    }
                    for (int x = 0; x < n; x++) {
                        for (int y = 0; y < n; y++) {
                            if (com.has(x, y) && thread[x] == f[0] && at[x] > f[1] && thread[y] == g[0] && at[y] < g[1]) {
                                return true;
                            }
                        }
                    }
                    return false;
                }
                boolean fenceFirst = a >= n;
                int[] f = fences.get((fenceFirst ? a : b) - n);
                int e = fenceFirst ? b : a;
                if (!exists[e] || mode(e) != Mode.VOLATILE) {
                    return false;
                }
                if (thread[e] == f[0]) {
                    return fenceFirst ? f[1] < at[e] : at[e] < f[1];
                }
                for (int x = 0; x < n; x++) {
                    if (thread[x] == f[0] && (fenceFirst ? at[x] > f[1] && com.has(x, e) : at[x] < f[1] && com.has(e, x))) {
                        return true;
                    }
                }
                return false;
            });
            return s.acyclic();
        }
    }
}
