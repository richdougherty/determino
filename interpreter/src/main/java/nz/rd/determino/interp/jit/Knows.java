package nz.rd.determino.interp.jit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.sched.Chooser;

/**
 * What a compiler knows while a thread runs, and so need not ask memory for: the freedom a compiler has with plain
 * fields, modelled as the program runs and not by rewriting its code.
 *
 * <p>For each thread: the value it last read from or wrote to each plain field, since the last thing that makes a
 * compiler forget. At a plain read of a field with a known value, compiled code may use that value and make no
 * access at all. Whether the code at one place in a method does so is one choice of the run, made the first time
 * it could and kept: code is compiled one way. This one rule gives a second read that takes the first's value
 * (the spec's corpus/hotspot-c2-elim E24), a read that takes the value just stored (E20), and a read in a loop made
 * once before it (E41 to E44: {@code while (!done) {}} never reads again), without looking for shapes of code.
 *
 * <p>What makes it forget ({@link #forget}; E34, E42): a call or a return, a monitor, an allocation, a throw; a
 * store to a field makes it forget that field in every other object (they may be the same object). A volatile
 * access of any field ({@link #volatileAccess}) makes C2 forget everything (E38: a stored value is never found above
 * the barrier that follows a volatile store); C1 forgets what it read and keeps what it stored (the spec's
 * evidence/c1-loads: {@code s.a = 1; s.w = 1; t = s.v; return s.a + t} with w, v volatile has no load of a).
 *
 * <p>C1 here is C1 compiling alone, and it knows values around a loop as C2 does: its listing for
 * {@code while (!s.flag) { if (++k >= n) break; }} has one load of flag, before the loop (evidence/c1-loads). Under
 * tiered compilation C1's profiling levels are said, from a reading only (corpus/hotspot-ports CI7), not to hoist
 * such a load; that is not a separate tier here.
 *
 * <p>A store that is overwritten (E11 to E14, C2 only): compiled code may not make a plain store at all when the next
 * thing its thread does to that field is another store to the same place. Whether the code at one place drops its
 * store is again one choice, kept; a run in which the store was dropped and then something else came first (a read
 * of the field in any object, a branch, or anything from the list above) is no run, as with a processor's wrong
 * prediction: the compiler would not have compiled it so.
 *
 * <p>Our reading: this is an upper bound on these rules, not C2 itself. C2 reuses a value only where its graph shows
 * one memory state; here it is reused on any path that met nothing from the list, which C2 reaches only after
 * some of its loop and branch transformations. And a lower bound on the rest: no call is inlined, so nothing is known
 * across one; arrays, and locks that are removed are not here yet. Nothing for OpenJ9. Known to be narrower in C2
 * than here: an allocation makes C2 forget only fields of the class allocated (E35, E42), and a store to a field
 * leaves it known in an object C2 can show to be a different one (E32).
 */
public final class Knows {
    /** No value is known. */
    public static final Object NOTHING = new Object();

    public enum Use { ALWAYS, CHOICE }

    /** C2: stores may be dropped, and a volatile access makes it forget what it stored too. */
    private final boolean c2;
    private final Use use;
    private final Chooser chooser;
    private final List<Map<Loc, Object>> known = new ArrayList<>();
    /** For each place in the code where a value was known: whether the code there uses it. */
    private final Map<String, Boolean> uses = new HashMap<>();
    /** For each thread: the places whose last store was dropped and is still to be overwritten. */
    private final List<java.util.Set<Loc>> dropped = new ArrayList<>();

    /** For each thread: which of the known values are known from a store (not from a read). */
    private final List<java.util.Set<Loc>> stored = new ArrayList<>();

    private Knows(boolean c2, Use use, Chooser chooser) {
        this.c2 = c2;
        this.use = use;
        this.chooser = chooser;
    }

    /** What the platform's compiler knows, or null if its code asks memory every time. */
    public static Knows of(Platform p, Use use, Chooser chooser) {
        if (p.vm() != Platform.Vm.HOTSPOT || p.tier() == Platform.Tier.INTERPRETER || p.arch() == Platform.Arch.SEQUENTIAL) {
            return null;
        }
        return new Knows(p.tier() == Platform.Tier.C2, use, chooser);
    }

    private Map<Loc, Object> of(int thread) {
        while (known.size() <= thread) {
            known.add(new HashMap<>());
        }
        return known.get(thread);
    }

    /** Who has written each field since there were two threads: one thread, or {@link #SEVERAL}. */
    private final Map<Loc, Integer> writers = new HashMap<>();
    private static final int SEVERAL = -2;

    /** Every store to a field, by any way (an instruction, a VarHandle, Unsafe), once there are two threads. */
    public void written(int thread, Loc loc) {
        writers.merge(loc, thread, (was, now) -> was.equals(now) ? was : SEVERAL);
    }

    /**
     * At a plain read at {@code site}: the value the code uses without reading, or {@link #NOTHING} if it reads.
     *
     * <p>Where no other thread has written the field in this run, the read is simply made: memory holds what is
     * known, so using it would be no other run, and nothing is asked. That is not "a place only one thread has
     * touched" (which lost outcomes): a field handed to another thread and back with every access in order has
     * been written by another, and there the known value may be old.
     */
    public Object use(int thread, Loc loc, String site) {
        Map<Loc, Object> k = of(thread);
        if (!k.containsKey(loc)) {
            return NOTHING;
        }
        Integer writer = writers.get(loc);
        if (writer == null || writer == thread) {
            return NOTHING;
        }
        Boolean uses = this.uses.get(site);
        if (uses == null) {
            uses = use == Use.ALWAYS || chooser.choose("uses the known value", 2) == 1;
            this.uses.put(site, uses);
        }
        return uses ? k.get(loc) : NOTHING;
    }

    private java.util.Set<Loc> dropped(int thread) {
        while (dropped.size() <= thread) {
            dropped.add(new java.util.HashSet<>());
        }
        return dropped.get(thread);
    }

    /**
     * At a plain store at {@code site}, before it is made: whether the code drops it, counting on a later store to
     * the place. {@code another}: whether the method has another store to this field at all (if not, it never does).
     */
    public boolean drops(int thread, Loc loc, String site, boolean another) {
        dropped(thread).remove(loc); // this store is the one an earlier dropped store counted on
        if (!c2 || !another) {
            return false;
        }
        Boolean drops = uses.get(site + "!");
        if (drops == null) {
            // Always a choice, even where known values are always used: a store may be dropped only where it is overwritten.
            drops = chooser.choose("drops the store", 2) == 1;
            uses.put(site + "!", drops);
        }
        if (drops) {
            dropped(thread).add(loc);
        }
        return drops;
    }

    /** A read of a field is about to be made or answered from what is known: no dropped store to that field may be waiting. */
    public void reads(int thread, Loc loc) {
        for (Loc l : dropped(thread)) {
            if (l.index == loc.index) {
                throw new nz.rd.determino.interp.cpu.Squashed("a store to " + l + " was dropped and then its field was read");
            }
        }
    }

    private void nothingDropped(int thread, String what) {
        if (!dropped(thread).isEmpty()) {
            throw new nz.rd.determino.interp.cpu.Squashed("a store was dropped and then came " + what);
        }
    }

    /** A plain read was made and gave {@code value} (which may be a load's unfinished value). */
    public void read(int thread, Loc loc, Object value) {
        of(thread).put(loc, value);
        stored(thread).remove(loc);
    }

    /** A plain store was made: the field is known in this object and no longer in any other. */
    public void wrote(int thread, Loc loc, Object value) {
        Map<Loc, Object> k = of(thread);
        k.keySet().removeIf(l -> l.index == loc.index && l.base != loc.base);
        k.put(loc, value);
        stored(thread).removeIf(l -> l.index == loc.index);
        stored(thread).add(loc);
    }

    private java.util.Set<Loc> stored(int thread) {
        while (stored.size() <= thread) {
            stored.add(new java.util.HashSet<>());
        }
        return stored.get(thread);
    }

    /** A volatile access, of any field. */
    public void volatileAccess(int thread) {
        nothingDropped(thread, "a volatile access");
        if (c2) {
            forget(thread);
        } else {
            of(thread).keySet().retainAll(stored(thread));
        }
    }

    /** Something a compiler does not see through. */
    public void forget(int thread) {
        nothingDropped(thread, "something a compiler does not see through");
        of(thread).clear();
        stored(thread).clear();
    }

    /** A branch: no store may be waiting to be overwritten across one (E14). */
    public void branch(int thread) {
        nothingDropped(thread, "a branch");
    }

    /** For telling one state of the machine from another. */
    public void state(nz.rd.determino.interp.Digest d) {
        d.add(known.size());
        for (int thread = 0; thread < known.size(); thread++) {
            Map<Loc, Object> k = known.get(thread);
            d.add(k.size());
            for (Map.Entry<Loc, Object> e : k.entrySet()) {
                nz.rd.determino.interp.Digest part = d.apart().add(thread).value(e.getKey().base).add(e.getKey().index);
                if (e.getValue() instanceof nz.rd.determino.interp.cpu.Late l) {
                    l.state(part);
                } else {
                    part.value(e.getValue());
                }
                d.addUnordered(part);
            }
        }
        state(stored, 4, d);
        state(dropped, 3, d);
        for (Map.Entry<Loc, Integer> e : writers.entrySet()) {
            d.addUnordered(d.apart().add(5).add(e.getValue()).value(e.getKey().base).add(e.getKey().index));
        }
        for (Map.Entry<String, Boolean> e : uses.entrySet()) {
            d.addUnordered(d.apart().add(e.getKey()).add(e.getValue()));
        }
    }

    /** For each thread a set of places; {@code kind} tells the two such lists apart. */
    private static void state(List<java.util.Set<Loc>> sets, int kind, nz.rd.determino.interp.Digest d) {
        for (int thread = 0; thread < sets.size(); thread++) {
            for (Loc l : sets.get(thread)) {
                d.addUnordered(d.apart().add(kind).add(thread).value(l.base).add(l.index));
            }
        }
    }
}
