package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Spins;

/**
 * Which runs a run of a search exposes: those that do as it did up to one of its choices and choose otherwise there. What a
 * search leaves out as needless is left out here, but for the runs that show themselves needless on the way
 * ({@link SearchRun}). It looks at nothing but what the run {@link Recorded recorded}, and keeps nothing.
 *
 * @param bound the most departures a run may have
 * @param foresees whether the search leaves out runs that would be pruned
 * @param finishes whether a run found to be needless is finished, in the usual order, for its outcome to be looked for among the
 *     others' ({@link Explorer.Setup#finishes})
 */
record Expander(int bound, Reduction reduction, Spins spins, boolean foresees, boolean finishes) {
    /** The runs exposed, in the order the search makes them, and how many points of departure {@link #spins} left out. */
    record Exposed(List<Explorer.Child> children, long spinsSkipped) {}

    /** The runs that {@code run}, of at most {@code stepLimit} steps, exposes. {@code way} is what it was made with ({@link Explorer.Child#way}). */
    Exposed expose(Recorded run, Recorded.Way way, long stepLimit) {
        List<Object> prefix = run.prefix;
        List<Recorded.Node> nodes = run.nodes;
        List<Object> path = new ArrayList<>(prefix.size() + nodes.size());
        path.addAll(prefix);
        for (Recorded.Node node : nodes) {
            path.add(
                    switch (node) {
                        case Recorded.Next n -> n.enabled().get(n.chosen()).id();
                        case Recorded.Resolve r -> 0;
                    });
        }
        List<Explorer.Child> children = new ArrayList<>();
        int cut = prefix.size();
        boolean[] last = lastRepeats(nodes);
        Siblings among = run.past == null || run.sharesUnseen ? null : new Siblings(run.past, stepLimit, run.keepers);
        long spinsSkipped = 0;
        int at = -1;
        Recorded.Way latest = way; // The step that a choice of a step's own is part of.
        for (Recorded.Node node : nodes) {
            at++;
            switch (node) {
                case Recorded.Next n -> {
                    if (!spins.tries(n.repeat()) && !last[at]) {
                        // A repeat the setting doesn't try: count what it would have exposed, and expose nothing.
                        for (int a = 0; a < n.enabled().size(); a++) {
                            if (a != n.chosen()
                                    && !n.sleep().containsKey(n.enabled().get(a).id())
                                    && n.departuresBefore() + (a != 0 ? 1 : 0) <= bound) {
                                spinsSkipped++;
                            }
                        }
                        latest = null;
                    } else {
                        latest = new Recorded.Way(path, cut, n, n.chosen(), known(n.sleep()), run.passed, n.did());
                        expose(latest, among, false, children);
                    }
                }
                case Recorded.Resolve r -> {
                    Recorded.Way of = latest != null
                                    && (r.did() == latest.did() || (r.did() != null && r.did() == run.another))
                            ? latest
                            : null;
                    for (int v = 1; v < r.size(); v++) {
                        if (r.departuresBefore() + 1 <= bound) {
                            children.add(new Explorer.Child(
                                    path,
                                    cut,
                                    v,
                                    known(r.sleep()),
                                    r.departuresBefore() + 1,
                                    null,
                                    false,
                                    run.passed,
                                    null,
                                    of,
                                    false));
                        }
                    }
                }
            }
            cut++;
        }
        if (way != null && run.another != null && reduction != Reduction.NONE) {
            Op did = way.did().op();
            Op all = did.and(run.another.op());
            if (!did.touches(Op.ANYTHING) && !all.equals(did)) {
                expose(
                        new Recorded.Way(
                                way.path(), way.cut(), way.at(), way.went(), way.before(), way.passed(), Recorded.Did.known(all)),
                        null,
                        true,
                        children);
            }
        }
        return new Exposed(children, spinsSkipped);
    }

    /**
     * The runs that take another step at a choice than {@code way}'s, in its place and after it. {@code again} if they
     * have been made, going by less than the step may do: then only those that can still take it that way, a departure more.
     */
    private void expose(Recorded.Way way, Siblings among, boolean again, List<Explorer.Child> children) {
        Recorded.Next n = way.at();
        boolean sleeping = reduction == Reduction.SLEEP_SETS;
        Map<String, Recorded.Did> asleep = sleeping ? new HashMap<>(way.before()) : Map.of();
        Op usual = way.did().op(); // The run took it: a departure is only ever from the usual step.
        List<Op> passed = null;
        for (int a = way.went() == n.chosen() ? 0 : way.went() + 1; a < n.enabled().size(); a++) {
            Choice.View alt = n.enabled().get(a);
            int after = n.departuresBefore() + (a != 0 ? 1 : 0);
            if (a == n.chosen() || asleep.containsKey(alt.id()) || after > bound - (again ? 1 : 0)) {
                continue;
            }
            if (reduction == Reduction.NEEDED_DEPARTURES
                    && a != 0
                    && n.chosen() == 0
                    && usual.isLocal()
                    && (AgentView.of(alt).rank() != Engine.Rank.LAZY || busyWithout(n.enabled(), a, List.of(), usual))) {
                // The usual step touches nothing shared: nothing can race with it.
                if (finishes) {
                    children.add(new Explorer.Child(
                            way.path(), way.cut(), alt.id(), Map.of(), after, null, false, passing(way, usual), null, null, true));
                }
                continue;
            }
            Map<String, Recorded.Did> childSleep = Map.of();
            Recorded.Way taken = null;
            if (sleeping) {
                // What was explored from here before this alternative: the run's own choice, and earlier alternatives.
                Map<String, Recorded.Did> before = new HashMap<>(asleep);
                before.put(n.enabled().get(way.went()).id(), way.did());
                Map<String, Recorded.Did> sleep = new HashMap<>();
                before.forEach((id, step) -> {
                    if (!step.declared().conflicts(AgentView.of(alt).op())) {
                        sleep.put(id, step); // The run asks what else it did, which may not be known yet.
                    }
                });
                childSleep = sleep;
                Recorded.Did did = new Recorded.Did(AgentView.of(alt).op());
                taken = new Recorded.Way(way.path(), way.cut(), n, a, before, way.passed(), did);
                asleep.put(alt.id(), did);
            }
            if (a != 0 && passed == null) {
                passed = passing(way, usual);
            }
            children.add(new Explorer.Child(
                    way.path(),
                    way.cut(),
                    alt.id(),
                    childSleep,
                    after,
                    a != 0 && among != null && n.among() != null && AgentView.of(alt).rank() != Engine.Rank.LAZY
                            ? new Siblings.Leaf(among, n.among(), alt.id())
                            : null,
                    AgentView.of(alt).rank() != Engine.Rank.LAZY
                            && (n.waiting().contains(alt.id())
                                    || (alt.instead() != null && n.waiting().contains(alt.instead()))),
                    a != 0 ? passed : way.passed(),
                    taken == null ? null : taken.did(),
                    taken,
                    false));
        }
    }

    private static List<Op> passing(Recorded.Way way, Op usual) {
        List<Op> passed = new ArrayList<>(way.passed());
        passed.add(usual);
        return passed;
    }

    private static Map<String, Recorded.Did> known(Map<String, Op> asleep) {
        Map<String, Recorded.Did> known = new HashMap<>();
        asleep.forEach((id, op) -> known.put(id, Recorded.Did.known(op)));
        return known;
    }

    /**
     * For each of {@code nodes}, whether it is the last of a stretch of repeats of its usual step: no later node
     * repeats that step further. The search always departs there, so a loop that goes round until the run's end is
     * also tried as late as it went.
     */
    private boolean[] lastRepeats(List<Recorded.Node> nodes) {
        boolean[] last = new boolean[nodes.size()];
        if (spins == Spins.EVERY) {
            return last;
        }
        Map<Op, Long> later = new HashMap<>(); // Each step's repeat number at the next node that takes it.
        for (int i = nodes.size() - 1; i >= 0; i--) {
            if (nodes.get(i) instanceof Recorded.Next n) {
                Op op = AgentView.of(n.enabled().get(0)).op();
                Long next = later.put(op, n.repeat());
                last[i] = next == null || next != n.repeat() + 1;
            }
        }
        return last;
    }

    /**
     * Whether, with the usual agent and everything in {@code waiting} having stepped first, something other than
     * time could still step where the lazy agent {@code enabled[lazy]} does: an agent that is neither, whose step
     * none of theirs conflicts with (so they leave it able to). {@code usual} is what the usual agent's step did.
     */
    static boolean busyWithout(List<Choice.View> enabled, int lazy, Collection<Op> waiting, Op usual) {
        for (int i = 1; i < enabled.size(); i++) {
            Choice.View v = enabled.get(i);
            if (i == lazy || AgentView.of(v).rank() == Engine.Rank.LAZY || AgentView.of(v).op().conflicts(usual)) {
                continue;
            }
            boolean stays = true;
            for (Op op : waiting) {
                stays &= !op.conflicts(AgentView.of(v).op());
            }
            if (stays) {
                return true;
            }
        }
        return false;
    }
}
