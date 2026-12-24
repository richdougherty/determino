package nz.rd.determino.run;

import java.util.HashMap;
import java.util.Map;
import java.util.SplittableRandom;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.engine.Steering;
import nz.rd.determino.internal.engine.Unwatching;

/**
 * Makes every choice of a run ({@link Choice}). With the program, it determines the run: an oracle made the same
 * way, with the same seed, gives the same run every time. One oracle is for one run: it keeps its place in it.
 */
public interface Oracle {
    /**
     * Which enabled agent steps next: an index into {@code choice.enabled()}. Option 0 is the usual one, and
     * anything else is a departure the run's schedule records. Asked only when more than one agent can step and
     * fairness (an agent passed over for too long goes next) doesn't decide.
     */
    int next(Choice.Next choice);

    /**
     * How the step being taken turns out: an index into {@code choice.options()}. Option 0 is the usual one, and
     * anything else is a departure the run's schedule records. Asked only when there are two options or more.
     */
    int resolve(Choice.Resolve choice);

    /**
     * Always the usual option: the running thread runs on until it blocks or ends, then the oldest thread that can
     * run; a store reaches memory at once; every read sees the latest write; time passes only when no thread can run;
     * nothing fails.
     */
    static Oracle usual() {
        return new Unwatching() {
            @Override
            public int next(Choice.Next c) {
                return 0;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return 0;
            }
        };
    }

    /**
     * Random runs from a seed. At each choice of who steps next, it departs from the usual agent with probability
     * {@code departureProbability}, picking one of the others uniformly. A choice of how a step turns out departs with
     * that choice's own probability ({@link Choice.Resolve#departProbability}, set by the option that made it).
     */
    static Oracle random(long seed, double departureProbability) {
        if (!(departureProbability >= 0 && departureProbability <= 1)) {
            throw new IllegalArgumentException("departureProbability is from 0 to 1, not " + departureProbability);
        }
        SplittableRandom r = new SplittableRandom(seed);
        return new Unwatching() {
            @Override
            public int next(Choice.Next c) {
                return r.nextDouble() < departureProbability ? 1 + r.nextInt(c.size() - 1) : 0;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return c.sample(r);
            }
        };
    }

    /**
     * The usual order of threads, with the choices of how a step turns out ({@link Choice.Resolve}: a stale read, a
     * message's latency, a fault) made as under {@link #random}: for what a program does with what the world does to
     * it, the threads left alone.
     */
    static Oracle randomOutcomes(long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        return new Unwatching() {
            @Override
            public int next(Choice.Next c) {
                return 0;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return c.sample(r);
            }
        };
    }

    /**
     * PCT (Burckhardt et al., ASPLOS 2010) over agents, not only threads: each agent gets a random priority when
     * first seen, the highest-priority enabled agent steps, and at {@code depth - 1} random points among the first
     * {@code expectedSteps} choices the agent that stepped drops below all that no such point dropped: each point has a
     * priority of its own, so of two that were dropped, either may be the lower. A store buffer that draws a low
     * priority is a store delayed for long; a clock, time that waits. Choices of how a step turns out are made as
     * under {@link #random}. A bug of depth {@code d} (one that needs {@code d} steps in a particular order) is found
     * with probability at least 1/(n k^(d-1)) a run, for {@code n} agents and {@code k} steps.
     *
     * <p>No timeslice: an agent runs on until it blocks or a change point drops it. A thread spinning while it waits
     * for a lower-priority one doesn't starve it: the engine makes a spinning thread stand aside
     * whatever the oracle, and the spinners' turn, which lets it look again, gets no priority: it goes only when no
     * thread can step.
     */
    static Oracle pct(long seed, int depth, long expectedSteps) {
        return pct(seed, depth, expectedSteps, 0, false);
    }

    /**
     * {@link #pct(long, int, long)} with a timeslice: an agent chosen {@code timeslice} times in a row while another
     * was enabled drops below everyone, as an OS timeslice would end. Widens the search with departures in long
     * runs that the change points alone rarely place. 0 turns it off; a seed then gives {@code pct}'s schedule.
     */
    static Oracle pct(long seed, int depth, long expectedSteps, int timeslice) {
        if (timeslice < 0) {
            throw new IllegalArgumentException("timeslice must be >= 0 (0 for none), not " + timeslice);
        }
        return pct(seed, depth, expectedSteps, timeslice, false);
    }

    /**
     * PCT over threads alone, as in the paper: priorities, change points and steps
     * counted are the threads'. Every other agent keeps its usual place (a store buffer goes first, the clock only
     * when no thread can step), so stores reach memory at once and time passes only when nothing else can. A narrower
     * search, and a comparison: each of it and {@link #pct(long, int, long)} finds schedules the other misses.
     */
    static Oracle pctClassic(long seed, int depth, long expectedSteps) {
        return pct(seed, depth, expectedSteps, 0, true);
    }

    private static Oracle pct(long seed, int depth, long expectedSteps, int timeslice, boolean threadsOnly) {
        if (depth < 1) {
            throw new IllegalArgumentException("depth is the number of priority changes plus one: at least 1, not " + depth);
        }
        SplittableRandom r = new SplittableRandom(seed);
        // At which choice, and to what priority: the points are drawn in no order, so nor are their priorities.
        Map<Long, Integer> changes = new HashMap<>();
        while (changes.size() < Math.max(0, depth - 1) && changes.size() < expectedSteps) {
            changes.putIfAbsent(1 + r.nextLong(Math.max(1, expectedSteps)), -1 - changes.size());
        }
        Map<String, Double> priority = new HashMap<>();
        double[] lowest = {-changes.size()};
        long[] choices = {0};
        String[] last = {null
        }; // The agent (for threadsOnly, the thread) chosen last, and how many times in a row with another enabled.
        int[] run = {0};
        return new Unwatching() {
            @Override
            public int next(Choice.Next c) {
                int first = 0, end = c.size(); // The agents that priorities order: all, or the threads.
                if (threadsOnly) {
                    while (first < end && AgentView.of(c.enabled().get(first)).rank() == Engine.Rank.EAGER) {
                        first++;
                    }
                    if (first > 0) {
                        return 0;
                    }
                    while (end > first && !c.enabled().get(end - 1).isThread()) {
                        end--;
                    }
                    if (end == first) {
                        return 0;
                    }
                }
                choices[0]++;
                String stepped = threadsOnly ? last[0] : c.key().agent();
                Integer changed = changes.get(choices[0]);
                if (changed != null && stepped != null && priority.containsKey(stepped)) {
                    priority.put(stepped, (double) changed);
                }
                if (timeslice > 0 && run[0] >= timeslice) {
                    priority.put(last[0], lowest[0] -= 1); // Its timeslice is over: below everyone.
                    run[0] = 0;
                }
                // The spinners' turn only lets threads that wait by spinning look again: ahead of a thread that could
                // change what they wait for, a priority for it would starve that thread (the turn and the spinners
                // alternating, which no timeslice ends). It goes when no thread can step.
                boolean threadEnabled = false;
                for (int i = first; i < end; i++) {
                    threadEnabled |= c.enabled().get(i).isThread();
                }
                int best = first;
                double top = Double.NEGATIVE_INFINITY;
                for (int i = first; i < end; i++) {
                    if (threadEnabled && c.enabled().get(i).id().equals(Engine.SPIN)) {
                        continue;
                    }
                    double p = priority.computeIfAbsent(c.enabled().get(i).id(), k -> r.nextDouble());
                    if (p > top) {
                        top = p;
                        best = i;
                    }
                }
                String id = c.enabled().get(best).id();
                run[0] = end - first == 1 ? (id.equals(last[0]) ? run[0] : 0) : id.equals(last[0]) ? run[0] + 1 : 1;
                last[0] = id;
                return best;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return c.sample(r);
            }
        };
    }

    /**
     * POS, partial order sampling (Yuan, Yang and Gu, CAV 2018), over agents as {@link #pct(long, int, long)} is:
     * each pending step has a random priority, the highest-priority enabled one is taken, and then every pending
     * step that conflicts with it (one touches what the other changes) draws a fresh priority while the others keep theirs. An
     * agent's next step, and a step newly enabled, draw fresh ones too. No depth and no step bound: a race is
     * reversed with probability about 1/2 wherever it falls, where {@link #random} reverses it only at a switch.
     * Choices of how a step turns out are made as under {@link #random}.
     *
     * <p>The engine asks only when there is a choice, so a step taken alone is seen afterwards, by its agent's op
     * having changed; only the step taken last (by {@link Choice.Key#agent}, the op it showed at the last choice)
     * re-randomizes what conflicts with it.
     */
    static Oracle pos(long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        Map<String, Op> pending = new HashMap<>(); // Each agent's op, if it was enabled at the last choice.
        Map<String, Double> priority = new HashMap<>();
        return new Unwatching() {
            @Override
            public int next(Choice.Next c) {
                String stepped = c.key().agent();
                Op taken = pending.get(stepped);
                Map<String, Op> now = new HashMap<>();
                int best = 0;
                double top = Double.NEGATIVE_INFINITY;
                for (int i = 0; i < c.size(); i++) {
                    Choice.View v = c.enabled().get(i);
                    Op was = pending.get(v.id());
                    if (was == null
                            || !was.equals(AgentView.of(v).op())
                            || v.id().equals(stepped)
                            || (taken != null && AgentView.of(v).op().conflicts(taken))) {
                        priority.put(
                                v.id(), r.nextDouble()); // Newly enabled, a new step, or racing with the one taken.
                    }
                    now.put(v.id(), AgentView.of(v).op());
                    double p = priority.get(v.id());
                    if (p > top) {
                        top = p;
                        best = i;
                    }
                }
                pending.clear();
                pending.putAll(now);
                return best;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return c.sample(r);
            }
        };
    }

    /**
     * SURW, the selectively uniform random walk (Zhao, Wolff, Mathur, Roychoudhury, "Selectively Uniform Concurrency
     * Testing", ASPLOS 2025), over agents as {@link #pos} is. The interesting steps are those touching a
     * target the profile saw raced on; each agent's weight is how many interesting
     * steps it has left (the profile's count less those taken, and its unborn descendants' counts: a spawned agent's
     * id extends its parent's). An agent drawn by weight is the one whose interesting step goes next, which samples
     * the interleavings of the interesting steps uniformly when the counts are right; every other step goes by a
     * plain random walk, and an agent about to take an interesting step out of turn waits. A choice the engine
     * doesn't offer (one agent enabled, or fairness) is still counted, as the oracle listens. Outcome choices depart
     * as under {@link #random}.
     *
     * <p>As the paper's own implementation (and Fray's) does: when the drawn agent's descendant appears, the turn
     * passes to it with probability its weight over the parent's; an agent with an interesting step and no weight
     * left is given 1; when every enabled agent waits, the draw starts over.
     */
    static Oracle surw(long seed, Profile profile) {
        return new Surw(seed, profile);
    }

    /** What a run did that {@link #surw} weighs by. */
    final class Profile {
        /** Each agent's count of interesting steps. */
        final Map<String, Long> counts;
        /**
         * The targets that make a step interesting: those two agents touched, at least one changing it (what the program
         * races on).
         */
        final java.util.Set<Object> targets;

        Profile(Map<String, Long> counts, java.util.Set<Object> targets) {
            this.counts = Map.copyOf(counts);
            this.targets = java.util.Set.copyOf(targets);
        }

        @Override
        public String toString() {
            return "Profile[counts=" + counts + ", targets=" + targets + "]";
        }

        boolean interesting(Op op) {
            for (Op.Touch t : op.touches()) {
                if (targets.contains(t.target())) {
                    return true;
                }
            }
            return false;
        }

        /** The profile of the usual run: {@code run} runs the program once under the oracle it is given. */
        public static Profile of(java.util.function.Function<Oracle, Outcome> run) {
            Map<String, java.util.List<Op>> steps = new java.util.LinkedHashMap<>();
            class Profiling implements Oracle, Engine.Listener {
                @Override
                public int next(Choice.Next c) {
                    return 0;
                }

                @Override
                public int resolve(Choice.Resolve c) {
                    return 0;
                }

                @Override
                public void onStep(Choice.View agent) {
                    steps.computeIfAbsent(agent.id(), k -> new java.util.ArrayList<>())
                            .add(AgentView.of(agent).op());
                }
            }
            run.apply(new Profiling());
            Map<Object, String> first = new HashMap<>(); // A target's first agent, or "" once a second has touched it.
            java.util.Set<Object> changed = new java.util.HashSet<>();
            steps.forEach((id, ops) -> {
                for (Op op : ops) {
                    for (Op.Touch t : op.touches()) {
                        first.merge(t.target(), id, (a, b) -> a.equals(b) ? a : "");
                        if (t.changes()) {
                            changed.add(t.target());
                        }
                    }
                }
            });
            java.util.Set<Object> targets = new java.util.HashSet<>();
            first.forEach((t, a) -> {
                if (a.isEmpty() && changed.contains(t)) {
                    targets.add(t);
                }
            });
            Profile none = new Profile(Map.of(), targets);
            Map<String, Long> counts = new HashMap<>();
            steps.forEach((id, ops) ->
                    counts.put(id, ops.stream().filter(none::interesting).count()));
            return new Profile(counts, targets);
        }
    }

    /**
     * Replays a schedule: at each choice the schedule names, its departure; everywhere else, the usual. A departure
     * that no longer fits (its agent isn't enabled, its option doesn't exist) is skipped if {@code lenient}, and
     * otherwise ends the run as {@code DIVERGED}, saying where. The agents the schedule holds are held as they were
     * ({@link Schedule#holds}), and a run made without fairness is replayed so ({@link Schedule#unfair}).
     */
    static Oracle replay(Schedule schedule, boolean lenient) {
        Map<Choice.Key, Object> wanted = new HashMap<>();
        Map<Choice.Key, String> was = new HashMap<>();
        for (Schedule.Departure d : schedule.departures()) {
            wanted.put(d.key(), d.value());
            was.put(d.key(), d.description());
        }
        class Replay implements Unwatching, Steering {
            @Override
            public java.util.List<Schedule.Hold> holds() {
                return schedule.holds();
            }

            @Override
            public boolean unfair() {
                return schedule.unfair();
            }

            @Override
            public int next(Choice.Next c) {
                Object v = wanted.get(c.key());
                if (v == null) {
                    return 0;
                }
                for (int i = 0; i < c.size(); i++) {
                    if (c.enabled().get(i).id().equals(v)) {
                        return i;
                    }
                }
                if (lenient) {
                    return 0;
                }
                throw new Engine.Diverged("at " + c.key() + " the schedule runs " + v + ", which can't run: "
                        + c.enabled() + (was.get(c.key()) == null ? "" : "; when recorded: " + was.get(c.key())));
            }

            @Override
            public int resolve(Choice.Resolve c) {
                Object v = wanted.get(c.key());
                if (v == null) {
                    return 0;
                }
                if (!(v instanceof Integer i)) {
                    if (lenient) {
                        return 0;
                    }
                    throw new Engine.Diverged("at " + c.key() + " the schedule runs " + v + " where the run chooses an option of "
                            + c.options() + " (" + c.what() + ")"
                            + (was.get(c.key()) == null ? "" : "; when recorded: " + was.get(c.key())));
                }
                if (i >= 0 && i < c.size()) {
                    return i;
                }
                if (lenient) {
                    return 0;
                }
                throw new Engine.Diverged(
                        "at " + c.key() + " the schedule takes option " + i + " of " + c.options() + " (" + c.what()
                                + ")" + (was.get(c.key()) == null ? "" : "; when recorded: " + was.get(c.key())));
            }
        }
        return new Replay();
    }
}
