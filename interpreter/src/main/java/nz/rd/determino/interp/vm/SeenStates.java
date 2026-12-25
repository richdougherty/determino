package nz.rd.determino.interp.vm;

import java.util.HashSet;
import java.util.Set;
import nz.rd.determino.interp.Digest;
import nz.rd.determino.interp.sched.Sleep;

/**
 * A search's memory of the states it has been in: at a choice of who steps next, a state seen before is not gone on
 * from.
 *
 * <p>Why nothing is lost, for a search that goes depth first by running the program again along a list of choices:
 * the check is made only at choices that no earlier run came to (beyond what is replayed, and where choices are
 * open). A state met there and seen before was first seen either on the path this run took to get here, or on a
 * path the search has left. On this path: the run has come round in a circle, and going round again reaches nothing
 * that leaving the circle the first time does not. On a path the search has left: depth first, it left only after
 * trying everything below that state. Either way every outcome that can follow has been, or will be, come to from the
 * first meeting. (This is also a fairness rule for free: a thread that spins while another could go on comes back
 * to a seen state, and the run that only spins is dropped.)
 *
 * <p>What this rests on: that the digest takes in all the state the future depends on, the result and what was
 * printed too (see {@link MachineState} and each layer's {@code state}); and that the 128 bits don't collide (see
 * {@link Digest}). The seen states are forgotten whenever the search starts over (a place newly found to be raced on
 * changes which steps there are).
 *
 * <p>A stretch with no choice at all (one thread able to run) is looked at every {@link #EVERY} steps: if it comes
 * back to a state of the same stretch, nothing else can ever happen, and the run is said to spin.
 *
 * <p><b>Going round with several threads.</b> The argument above is about runs that end. A program can also come to
 * a state from which <em>no</em> order of steps ends (two threads each waiting, awake, for a flag nobody will set):
 * every run into it meets a state of its own path and is dropped, and nothing would say so.
 * So the search keeps which state was reached from which, and which states a run ended after (ended, got
 * stuck, threw, was cut at a bound: anything but being dropped). When the search has had every schedule,
 * {@link #neverEnds} gives the choices to a state from which no run ended, if there is one: from there the program
 * has no end whatever is chosen (within the model, in a search that had every state). A circle that the program could leave if only the right thread were
 * chosen is not that, and is still dropped without a word: there another order ends.
 */
public final class SeenStates {
    static final int EVERY = 1024;

    /** A state at a choice of who steps: how the search first came to it, where it went on to, and whether a run ended after it. */
    private static final class Met {
        final Digest.Key from;
        final int[] choices; // those made since {@code from}
        final Set<Digest.Key> next = new HashSet<>();
        boolean ended;

        Met(Digest.Key from, int[] choices) {
            this.from = from;
            this.choices = choices;
        }
    }

    private final java.util.Map<Digest.Key, Met> seen = new java.util.LinkedHashMap<>();
    /**
     * The states at this run's choices of who steps, by the choice's number in the run; those of choices replayed
     * stand from the runs before. Null where no digest was taken (before the stretch a program marks for the search).
     */
    private final java.util.List<Digest.Key> path = new java.util.ArrayList<>();
    private final java.util.List<Integer> made = new java.util.ArrayList<>();
    private int choice;
    private nz.rd.determino.interp.sched.Trace trace;
    private final Set<Digest.Key> stretch = new HashSet<>();
    private int sinceChoice;
    public long digests;
    public long nanos;

    private boolean stretchesOnly;

    /**
     * For one run whose steps are picked at random: it remembers no state at a choice, as such a run may come to one
     * again and go on another way. It looks only at stretches with no choice: a run that goes round there never ends.
     */
    public static SeenStates ofStretches() {
        SeenStates s = new SeenStates();
        s.stretchesOnly = true;
        return s;
    }

    public void runStarts(nz.rd.determino.interp.sched.Trace trace) {
        this.trace = trace;
        stretch.clear();
        sinceChoice = 0;
        choice = 0;
        dropped = false;
    }

    /** Whether this run was dropped here, as it came to a state seen before. */
    private boolean dropped;

    /**
     * After each run. One that was not dropped here came to an end of some kind. A run that is no run of the model (a
     * processor guessed wrongly, a promise was not kept) is counted as an end too: a state that leads only to such is no
     * state of the program, and nothing goes round there. So a program that does go round, and from every state of its
     * circle could also guess wrongly, is not told; that is the safe side (found by one: a program with no loop
     * was told to go round on AArch64).
     */
    public void runEnded() {
        cut(choice);
        int last = last();
        if (!dropped && last >= 0) {
            seen.get(path.get(last)).ended = true;
        }
    }

    private void cut(int to) {
        while (path.size() > to) {
            path.remove(path.size() - 1);
            made.remove(made.size() - 1);
        }
    }

    /** The last choice of this run at which a state was taken, or -1. */
    private int last() {
        int i = path.size() - 1;
        while (i >= 0 && path.get(i) == null) {
            i--;
        }
        return i;
    }

    /**
     * The choices that lead to a state from which no run of the search ended, or null if every state has a way to an
     * end. Only an answer once the search has had every schedule.
     */
    public int[] neverEnds() {
        java.util.Map<Digest.Key, java.util.List<Digest.Key>> before = new java.util.HashMap<>();
        java.util.ArrayDeque<Digest.Key> todo = new java.util.ArrayDeque<>();
        Set<Digest.Key> canEnd = new HashSet<>();
        seen.forEach((k, m) -> {
            for (Digest.Key n : m.next) {
                before.computeIfAbsent(n, x -> new java.util.ArrayList<>()).add(k);
            }
            if (m.ended && canEnd.add(k)) {
                todo.add(k);
            }
        });
        while (!todo.isEmpty()) {
            for (Digest.Key b : before.getOrDefault(todo.remove(), java.util.List.of())) {
                if (canEnd.add(b)) {
                    todo.add(b);
                }
            }
        }
        for (Digest.Key k : seen.keySet()) {
            if (!canEnd.contains(k)) {
                java.util.ArrayDeque<int[]> parts = new java.util.ArrayDeque<>();
                for (Digest.Key at = k; at != null; at = seen.get(at).from) {
                    parts.push(seen.get(at).choices);
                }
                return parts.stream().flatMapToInt(java.util.Arrays::stream).toArray();
            }
        }
        return null;
    }

    public int size() {
        return seen.size();
    }

    /** Called before each step is picked, with how many could be. */
    void step(Machine vm, int actors) {
        int at = actors > 1 ? choice++ : -1;
        if (!stretchesOnly && !vm.chooser.fresh()) { // a random run is no replay of an earlier one
            return;
        }
        if (actors > 1) {
            stretch.clear();
            sinceChoice = 0;
            if (stretchesOnly) {
                return;
            }
            cut(at);
            int last = last();
            while (path.size() < at) {
                path.add(null);
                made.add(0);
            }
            Digest.Key k = digest(vm);
            Digest.Key from = last < 0 ? null : path.get(last);
            if (from != null) {
                seen.get(from).next.add(k);
            }
            if (seen.containsKey(k)) {
                dropped = true;
                throw new Sleep.Redundant();
            }
            java.util.List<nz.rd.determino.interp.sched.Trace.Choice> all = trace.made();
            int since = last < 0 ? 0 : made.get(last);
            seen.put(k, new Met(from, all.subList(since, all.size()).stream().mapToInt(nz.rd.determino.interp.sched.Trace.Choice::picked).toArray()));
            path.add(k);
            made.add(all.size());
        } else if (++sinceChoice % EVERY == 0 && !stretch.add(digest(vm))) {
            throw new Machine.Spins();
        }
    }

    private Digest.Key digest(Machine vm) {
        long start = System.nanoTime();
        Digest.Key k = MachineState.of(vm);
        nanos += System.nanoTime() - start;
        digests++;
        return k;
    }
}
