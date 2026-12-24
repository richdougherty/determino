package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import nz.rd.determino.run.Reduction;

/**
 * Every agent of a run, in the usual order: who steps when nobody departs. An eager agent comes in at the front when
 * it becomes enabled (a new store reaches memory before anything else happens); then the thread that is running (it
 * runs on); then the other threads, oldest first; then the eager agents that have been passed over (a store left in
 * its buffer stays there while any thread can run); and lazy agents: a thread that has paused ({@link Ctx#pause})
 * spins again when no thread can do anything else, and time passes when nothing at all can happen.
 *
 * <p>A departure puts one agent at the front and costs nothing more for as long as it can go on: a store left in
 * its buffer while its thread runs on is one departure, however long the thread runs, and however many other
 * threads then take their turns. (Were it kept just before the other threads, each hand-over from one thread to the
 * next would be a departure past the buffer: a cost that depends on how early the store was made, which the
 * reduction can't allow.) The order remembers only who is running, not who ran
 * before: a thread that was preempted takes its place by age again; after a machine's step out of turn (a tick, a
 * late store) nobody is running; and a thread that can't go on is not running, so that when a tick or a turn lets it
 * go on it has no place but its age's. That is what lets a search drop departures nothing raced with
 * ({@link Reduction#NEEDED_DEPARTURES}) and stay exact under a bound.
 *
 * <p>Under {@link Config#oldestFirst} false, the threads behind the running one are in the order of most recent use.
 */
final class AgentOrder implements Iterable<Engine.Agent> {
    private final boolean oldestFirst;
    /** Steps that may not be taken yet: a machine's agent held is not enabled ({@link Engine.Hold}); null for none. */
    private final MachineHolds holding;

    private final List<Engine.Agent> order = new ArrayList<>();
    /** The machine's agents among them, in the order they were added. */
    final List<Engine.Internal> machine = new ArrayList<>();
    /**
     * The last list {@link #enabled()} gave, filled again each time: the engine asks once a step and keeps it only
     * for that step. A caller inside the making of one ({@code enabled()} asked again from a guard) gets a list of
     * its own.
     */
    private List<Engine.Agent> lastEnabled = new ArrayList<>();
    /** How many {@link #enabled()} calls are on the stack: the scratch list is only the outermost one's. */
    private int computing;
    /** {@link #byAge}'s scratch list: the threads it puts in their places. */
    private final List<ProgramThread> rest = new ArrayList<>();
    /** How many eager agents {@link #order} has: with none, there are none to put by name. */
    private int eagerAgents;
    /** The thread that stepped last, while it can go on (only kept under {@link Config#oldestFirst}). */
    private ProgramThread running;
    /**
     * Whether everything is where a step of {@link #running} would put it: it has stepped, and since then no agent has
     * been added or has arrived. Then its next step leaves the order as it is.
     */
    private boolean settled;
    /** How many times the order has been gone over to put the threads in their places: for tests. */
    int placings;

    AgentOrder(boolean oldestFirst, MachineHolds holding) {
        this.oldestFirst = oldestFirst;
        this.holding = holding;
    }

    /**
     * Whether {@code a} can step: as it says, unless it is a machine's agent that a hold keeps back. (A thread asks the
     * hold itself, as it has to declare what it waits for.)
     */
    private boolean on(Engine.Agent a) {
        return a.enabled()
                && (holding == null || !(a instanceof Engine.Internal) || !holding.held(a));
    }

    @Override
    public Iterator<Engine.Agent> iterator() {
        return order.iterator();
    }

    /** Adds a thread, just spawned: behind every thread so far, as starting a thread doesn't preempt anyone. */
    void addThread(ProgramThread t) {
        settled = false;
        order.add(firstLazy(), t);
        if (oldestFirst && running != null) {
            byAge(running, false); // And then where its age puts it, at once: the list has no other order to be in.
        }
    }

    /** Takes out the agents that won't step again: a thread that has ended, a machine's agent that is over. */
    void dropEnded() {
        if (running != null && running.done) {
            nobodyRuns();
        }
        order.removeIf(a -> a instanceof Engine.Internal i ? i.over() : ((ProgramThread) a).done);
        for (Engine.Internal i : machine) {
            if (i.rank == Engine.Rank.EAGER && i.over()) {
                eagerAgents--;
            }
        }
        machine.removeIf(Engine.Internal::over);
    }

    /** The running thread can't go on: it takes its place by age. */
    private void nobodyRuns() {
        running = null;
        settled = false;
        byAge(null, false);
    }

    /** Adds a machine's agent: a lazy one last, any other just ahead of the lazy ones. */
    void add(Engine.Internal agent) {
        settled = false;
        if (agent.rank == Engine.Rank.EAGER) {
            eagerAgents++;
        }
        order.add(agent.rank == Engine.Rank.LAZY ? order.size() : firstLazy(), agent);
        machine.add(agent);
    }

    /**
     * Whether the machine has nothing to do: no thread can step, and no eager agent (a store in a buffer, a message
     * that has arrived). The one question time asks. When it is idle, a thread that spins has its turn, each longer
     * than the last while nothing changes for it; and when it is idle and nobody spins, the clock goes to the next
     * deadline. Ahead of work, either is a departure and a short one: a turn takes one spin, and the clock (only
     * where the scenario lets time pass while busy) a pause at most.
     */
    boolean idle() {
        for (Engine.Agent a : order) {
            if (a.rank != Engine.Rank.LAZY && on(a)) {
                return false;
            }
        }
        return true;
    }

    /** The agents that can step, in the usual order: the first is what happens when nobody departs. */
    List<Engine.Agent> enabled() {
        if (running != null && !running.enabled()) {
            // The running thread runs on; one that can't is not the running thread any more, whatever happens next.
            // Else a thread that blocks, and is let go on by a tick or a late store when nothing else could step,
            // would be ahead of its elders for having run last: a memory, and the reduction can't have one.
            nobodyRuns();
        }
        List<Engine.Agent> out;
        computing++;
        try {
            if (computing > 1) {
                out = new ArrayList<>();
            } else {
                out = lastEnabled;
                out.clear();
            }
            List<Engine.Agent> arrived = null;
            for (Engine.Agent a : order) {
                boolean on = (!a.onlyWhenQuiet || out.isEmpty()) && on(a);
                if (on && !a.wasEnabled && a.rank == Engine.Rank.EAGER) {
                    (arrived == null ? arrived = new ArrayList<>() : arrived).add(a);
                }
                a.wasEnabled = on;
                if (on) {
                    out.add(a);
                }
            }
            if (arrived != null) {
                settled = false;
                // Ahead of everything, with the eager agents that arrived before and haven't been passed since; among
                // themselves by name, not by which arrived last (that would be a memory too).
                for (Engine.Agent a : arrived) {
                    a.fresh = true;
                }
                List<Engine.Agent> fresh = new ArrayList<>();
                for (Engine.Agent a : order) {
                    if (a.fresh) {
                        fresh.add(a);
                    }
                }
                fresh.sort(Comparator.comparing(a -> a.id));
                order.removeAll(fresh);
                order.addAll(0, fresh);
                out.removeAll(fresh);
                fresh.removeIf(a -> !a.wasEnabled);
                out.addAll(0, fresh);
            }
            return out;
        } finally {
            computing--; // An agent's enabled() that throws must not leave the scratch list taken.
        }
    }

    /**
     * {@code chosen} has stepped, a departure if {@code departed}: a thread goes to the front, and under
     * {@link Config#oldestFirst} the others go back to their ages' places.
     */
    void stepped(Engine.Agent chosen, boolean departed) {
        if (settled && chosen == running) {
            return; // It runs on, as most steps do.
        }
        if (chosen.rank == Engine.Rank.THREAD && order.get(0) != chosen) {
            order.remove(chosen);
            order.add(0, chosen);
        }
        if (oldestFirst && (chosen.rank == Engine.Rank.THREAD || departed || chosen.rank == Engine.Rank.LAZY)) {
            // No memory of who ran before: behind the running thread (and the stores it has left waiting), the
            // threads are in the order they were started. After a machine's step out of turn, nobody is
            // running; nor once time has passed or the spinners have had their turn.
            running = chosen instanceof ProgramThread t ? t : null;
            byAge(running, true);
            settled = running != null;
        }
    }

    /**
     * Puts every thread but {@code running} where its age puts it, oldest first: after the running thread, or first
     * if nobody is running. With {@code passed}, a step has just been taken past every eager agent that could have
     * stepped: they are all behind the threads now. Without (the running thread has only stopped being that), the
     * eager agents that have just arrived stay ahead.
     */
    private void byAge(ProgramThread running, boolean passed) {
        placings++;
        int ahead = 0;
        while (!passed && ahead < order.size() && order.get(ahead).rank == Engine.Rank.EAGER) {
            ahead++;
        }
        List<ProgramThread> rest = this.rest;
        rest.clear();
        for (Engine.Agent a : order) {
            if (a instanceof ProgramThread t && t != running) {
                rest.add(t);
            }
        }
        if (!byAge(rest)) {
            rest.sort((a, b) -> elder(a.age, b.age));
        }
        // Most steps the threads are where their ages put them: the running thread runs on, and the others have not
        // moved. Then the list is left as it is, rather than taken apart and put back together.
        if (!inPlace(running, ahead, rest)) {
            order.removeIf(a -> a instanceof ProgramThread && a != running); // Just rest, without a search for each.
            order.addAll(running != null ? order.indexOf(running) + 1 : ahead, rest);
        }
        if (passed && eagerAgents > 0) {
            // The eager agents left behind keep no memory of which was left first: among themselves, by name.
            int first = -1;
            int last = -1;
            int eagerCount = 0;
            boolean byName = true;
            Engine.Agent previous = null;
            for (int i = 0; i < order.size(); i++) {
                Engine.Agent a = order.get(i);
                if (a.rank == Engine.Rank.EAGER) {
                    a.fresh = false;
                    if (first < 0) {
                        first = i;
                    }
                    last = i;
                    eagerCount++;
                    if (previous != null && previous.id.compareTo(a.id) > 0) {
                        byName = false;
                    }
                    previous = a;
                }
            }
            if (eagerCount >= 2 && !byName) {
                List<Engine.Agent> eager = new ArrayList<>(eagerCount);
                for (int i = first; i <= last; i++) {
                    if (order.get(i).rank == Engine.Rank.EAGER) {
                        eager.add(order.get(i));
                    }
                }
                eager.sort(Comparator.comparing(a -> a.id));
                int next = 0;
                for (int i = first; i <= last; i++) {
                    if (order.get(i).rank == Engine.Rank.EAGER) {
                        order.set(i, eager.get(next++));
                    }
                }
            }
        }
    }

    /** Whether {@code threads} are oldest first already: they mostly are, and a sort costs more than the look. */
    private static boolean byAge(List<ProgramThread> threads) {
        for (int i = 1; i < threads.size(); i++) {
            if (elder(threads.get(i - 1).age, threads.get(i).age) > 0) {
                return false;
            }
        }
        return true;
    }

    /** Whether the other threads come next after {@code running} (or after {@code ahead}), in the order of {@code rest}. */
    private boolean inPlace(ProgramThread running, int ahead, List<ProgramThread> rest) {
        int start = running != null ? order.indexOf(running) + 1 : ahead;
        if (start + rest.size() > order.size()) {
            return false;
        }
        for (int i = 0; i < rest.size(); i++) {
            if (order.get(start + i) != rest.get(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * A thread's age is its place in the spawn tree: a parent is older than its children, a thread older than its
     * later siblings, and of two threads with different parents the one nearer the root, then the one whose parent
     * is older. Not the order they were spawned in: which of two parents spawned first is a memory of who ran
     * before, and the reduction can't have one.
     */
    static int[] age(String id) {
        String[] parts = id.split("\\.");
        int[] age = new int[parts.length - 1];
        for (int i = 1; i < parts.length; i++) {
            age[i - 1] = Integer.parseInt(parts[i]);
        }
        return age;
    }

    private static int elder(int[] a, int[] b) {
        if (a.length != b.length) {
            return Integer.compare(a.length, b.length);
        }
        return Arrays.compare(a, b);
    }

    private int firstLazy() {
        int i = 0;
        while (i < order.size() && order.get(i).rank != Engine.Rank.LAZY) {
            i++;
        }
        return i;
    }
}
