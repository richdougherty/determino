package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;

/**
 * The reduction's lemma checked run by run on the engine itself,
 * not on a description of it. For every run R that plain search makes of a program within a bound, and every
 * place the rule would abandon it (a departure passed over an agent u, and u then stepped with nothing having
 * raced with its step), this builds the run the lemma says exists, R' = the same steps with u's moved to before
 * the departure, and runs it. The lemma claims three things, and each is checked: R' <em>is a run</em> (every agent
 * can step where it is asked to), it <em>ends the same</em>, and it <em>costs no more</em> departures.
 *
 * <p>Why this as well as comparing outcome sets ({@link ReductionCampaign}): a lost outcome needs a program big
 * enough to show the difference and a bound small enough to feel it (7.2 needed four threads and bound 3). A
 * failure of the lemma is local: it shows on the smallest run in which the swap is wrong, whether or not that
 * program has another route to the same outcome.
 *
 * <p>A {@code main}: {@code java -cp target/classes:target/test-classes nz.rd.determino.internal.engine.LemmaCheck [programs] [bound] [shapes: default|machine|spin|text:"..."] [firstSeed]};
 * {@code -Dbusy=true} for time passing while something could run.
 */
final class LemmaCheck {
    private LemmaCheck() {}

    private sealed interface Event {}

    private record Chose(List<Choice.View> enabled, List<Choice.View> blocked, int chosen) implements Event {}

    private record Stepped(Choice.View agent, List<Choice.View> blocked, List<Integer> resolves) implements Event {}

    private static Take take(Stepped s) {
        return new Take(s.agent().id(), s.agent().instead(), s.resolves(), AgentView.of(s.agent()).op().isLocal() || s.agent().instead() != null, s.agent().step());
    }

    /** One run, as it happened: every choice and every step, with the outcomes chosen inside each step. */
    private static final class Record implements Oracle, Engine.Listener {
        final Oracle search;
        final List<Event> events = new ArrayList<>();
        /** The outcomes chosen before the first step (none, as things are). */
        final List<Integer> before = new ArrayList<>();
        boolean cut;

        Record(Oracle search) {
            this.search = search;
        }

        @Override
        public int next(Choice.Next c) {
            int chosen;
            try {
                chosen = search.next(c);
            } catch (Engine.Prune p) {
                cut = true; // Over the bound: not a run of the search.
                throw p;
            }
            events.add(new Chose(c.enabled(), c.blocked(), chosen));
            return chosen;
        }

        @Override
        public int resolve(Choice.Resolve c) {
            int i = search.resolve(c);
            for (int e = events.size() - 1; e >= 0; e--) {
                if (events.get(e) instanceof Stepped s) {
                    s.resolves().add(i);
                    return i;
                }
            }
            before.add(i);
            return i;
        }

        @Override
        public void onStep(Choice.View agent) {
            onStep(agent, List::of);
        }

        @Override
        public void onStep(Choice.View agent, java.util.function.Supplier<List<Choice.View>> blocked) {
            events.add(new Stepped(agent, blocked.get(), new ArrayList<>()));
        }
    }

    /** A step to take: by whom, for whom, with which outcomes. */
    private record Take(String id, String instead, List<Integer> resolves, boolean skippable, String op) {
        /** @param skippable a step that another order of the same steps may not have: a local one, or a buffer's step that its thread took */
        Take {}
    }

    /** Runs a given sequence of steps, then the usual. */
    private static final class Replay implements Oracle, Engine.Listener {
        final List<Take> takes;
        int at;
        int resolved;
        String wrong;

        Replay(List<Take> takes) {
            this.takes = takes;
        }

        private static boolean is(Choice.View v, Take t) {
            return v.step().equals(t.op())
                    && (v.id().equals(t.id()) || v.id().equals(t.instead()) || (v.instead() != null && v.instead().equals(t.id())));
        }

        @Override
        public int next(Choice.Next c) {
            while (at < takes.size()) {
                for (int pass = 0; pass < 2; pass++) {
                    for (int i = 0; i < c.size(); i++) {
                        Choice.View v = c.enabled().get(i);
                        if (pass == 0 ? v.id().equals(takes.get(at).id()) && is(v, takes.get(at)) : is(v, takes.get(at))) {
                            return i;
                        }
                    }
                }
                for (int i = 0; i < c.size(); i++) {
                    Choice.View v = c.enabled().get(i);
                    if (v.id().equals(takes.get(at).id()) && (AgentView.of(v).op().isLocal() || v.instead() != null)) {
                        return i; // The same agent has a step first that the other order didn't: taken, and not counted.
                    }
                }
                if (!takes.get(at).skippable()) {
                    wrong = "step " + at + ": " + takes.get(at).id() + " can't step; those that can: " + c.enabled();
                    throw new Engine.Prune();
                }
                at++; // A local step, or a buffer's that its thread has taken already: this order doesn't have it.
            }
            return 0;
        }

        @Override
        public int resolve(Choice.Resolve c) {
            List<Integer> mine = at == 0 || at > takes.size() ? List.of() : takes.get(at - 1).resolves();
            int i = resolved < mine.size() ? mine.get(resolved) : 0;
            resolved++;
            return i < c.size() ? i : 0;
        }

        @Override
        public void onStep(Choice.View agent) {
            resolved = 0;
            if (at >= takes.size()) {
                return;
            }
            int k = at;
            while (k < takes.size() && !is(agent, takes.get(k)) && takes.get(k).skippable()) {
                k++;
            }
            if (k < takes.size() && is(agent, takes.get(k))) {
                at = k + 1;
            } else if (!AgentView.of(agent).op().isLocal() && agent.instead() == null) {
                wrong = "step " + at + ": " + agent + " stepped, not " + takes.get(at).id();
                throw new Engine.Prune();
            } // Else a step this order has and the other didn't: a local one, or a thread taking its buffer's.
        }
    }

    private record Ran(Outcome outcome, String wrong) {}

    private static Ran run(Body program, List<Take> takes, java.util.function.UnaryOperator<Config> configure) {
        Replay replay = new Replay(takes);
        Config c = configure.apply(new Config(replay));
        Engine.Fairness none = new Engine.Fairness(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, c.fairness().maxPause(), c.fairness().spin());
        return new Ran(Engine.run(program, c.fairness(none).listeningFirst(replay)), replay.wrong);
    }

    /** What went wrong, by kind, and the first of each. */
    static final class Tally {
        long runs, swaps;
        final Map<String, Integer> failures = new TreeMap<>();
        final Map<String, String> first = new TreeMap<>();

        void fail(String kind, String shown) {
            failures.merge(kind, 1, Integer::sum);
            first.putIfAbsent(kind, shown);
        }
    }

    private static boolean waitedFor(List<Choice.View> blocked, Op op) {
        for (Choice.View b : blocked) {
            if (op.conflicts(AgentView.of(b).op())) {
                return true;
            }
        }
        return false;
    }

    /** As {@code Explorer.busyWithout}. */
    private static boolean busyWithout(List<Choice.View> enabled, int lazy, java.util.Collection<Op> waiting) {
        Choice.View usual = enabled.get(0);
        for (int i = 1; i < enabled.size(); i++) {
            Choice.View v = enabled.get(i);
            if (i == lazy || AgentView.of(v).rank() == Engine.Rank.LAZY || AgentView.of(v).op().conflicts(AgentView.of(usual).op())) {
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

    /** Whether a step sets an eager agent going: it changes that agent's own queue (a store and its buffer, {@link Op.Unsaid}). */
    private static boolean setsGoing(Op step, Op agents) {
        for (Op.Touch t : step.touches()) {
            if (t.changes() && t.target() instanceof Op.Unsaid) {
                for (Op.Touch a : agents.touches()) {
                    if (a.target().equals(t.target())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** A step passed over: what it was, and the index of the step that went instead. */
    private record Passed(Op op, int departure) {}

    /** Checks every swap the rule relies on in one recorded run. */
    private static void check(Body program, Record r, java.util.function.UnaryOperator<Config> configure, Tally tally, String name) {
        List<Take> steps = new ArrayList<>();
        // For each step: whether it is an eager agent's, taken in its turn (it had just arrived).
        List<Boolean> arrived = new ArrayList<>();
        // For each step: whether it sets going the agent that steps next (a store and its buffer's step).
        List<Boolean> sets = new ArrayList<>();
        Stepped previous = null;
        boolean departed = false;
        for (Event e : r.events) {
            if (e instanceof Stepped s) {
                if (previous != null) {
                    sets.add(setsGoing(AgentView.of(previous.agent()).op(), AgentView.of(s.agent()).op()));
                }
                previous = s;
                steps.add(take(s));
                arrived.add(AgentView.of(s.agent()).rank() == Engine.Rank.EAGER && !departed);
                departed = false;
            } else {
                departed = ((Chose) e).chosen() != 0;
            }
        }
        sets.add(false);
        tally.runs++;
        Ran same = null;
        Map<String, Passed> passedOver = new HashMap<>();
        int step = 0;
        for (Event e : r.events) {
            if (e instanceof Chose c) {
                passedOver.values().removeIf(p -> waitedFor(c.blocked(), p.op()));
                Choice.View usual = c.enabled().get(0);
                if (c.chosen() != 0) {
                    List<Op> waiting = new ArrayList<>();
                    passedOver.values().forEach(p -> waiting.add(p.op()));
                    if (AgentView.of(c.enabled().get(c.chosen())).rank() == Engine.Rank.LAZY && !busyWithout(c.enabled(), c.chosen(), waiting)) {
                        passedOver.clear();
                    } else if (!waitedFor(c.blocked(), AgentView.of(usual).op())) {
                        passedOver.put(usual.id(), new Passed(AgentView.of(usual).op(), step));
                    }
                }
                continue;
            }
            Stepped s = (Stepped) e;
            String id = s.agent().id();
            Passed waited = passedOver.remove(id);
            if (waited == null && s.agent().instead() != null) {
                id = s.agent().instead();
                waited = passedOver.remove(id);
            }
            if (waited != null && !waitedFor(s.blocked(), waited.op())) {
                // The rule abandons the run here. The lemma: the same steps with this one before the departure.
                tally.swaps++;
                if (same == null) {
                    same = run(program, steps, configure);
                    if (same.wrong() != null) {
                        tally.fail("the run doesn't replay as itself", name + "\n    " + same.wrong() + "\n    " + show(steps));
                        return;
                    }
                }
                // If the step sets an eager agent going and that steps next, in its turn, the two move together (7.5).
                int end = step + 1 < steps.size() && arrived.get(step + 1) && sets.get(step) ? step + 2 : step + 1;
                List<Take> moved = new ArrayList<>(steps.subList(0, waited.departure()));
                moved.add(new Take(id, null, steps.get(step).resolves(), false, steps.get(step).op()));
                moved.addAll(steps.subList(step + 1, end));
                moved.addAll(steps.subList(waited.departure(), step));
                moved.addAll(steps.subList(end, steps.size()));
                Ran other = run(program, moved, configure);
                String what = name + "\n    R:  " + show(steps) + "\n    R': " + show(moved) + "\n    (step " + step + " moved to " + waited.departure() + ": "
                        + waited.op() + ")";
                if (other.wrong() != null) {
                    tally.fail("R' is not a run", what + "\n    " + other.wrong());
                } else if (!other.outcome().label().equals(same.outcome().label())) {
                    tally.fail("R' ends otherwise", what + "\n    R ends " + same.outcome().label() + ", R' ends " + other.outcome().label());
                } else if (other.outcome().schedule().departures().size() > same.outcome().schedule().departures().size()) {
                    tally.fail("R' costs more", what + "\n    R costs " + same.outcome().schedule().departures().size() + ", R' costs "
                            + other.outcome().schedule().departures().size() + ": " + other.outcome().schedule().departures());
                }
            }
            passedOver.values().removeIf(p -> p.op().conflicts(AgentView.of(s.agent()).op()));
            step++;
        }
    }

    private static String show(List<Take> steps) {
        StringBuilder sb = new StringBuilder();
        for (Take t : steps) {
            sb.append(t.id()).append(t.instead() == null ? "" : "(for " + t.instead() + ")").append(t.resolves().isEmpty() ? "" : t.resolves().toString()).append(' ');
        }
        return sb.toString();
    }

    /** Every run of {@code program} within {@code bound}, and every swap in each. */
    static void check(Body program, int bound, int maxRuns, boolean busy, Tally tally, String name) {
        java.util.function.UnaryOperator<Config> configure = c -> c.busyTime(busy).stepLimit(5000);
        Record[] last = new Record[1];
        List<Record> done = new ArrayList<>();
        Explorer.of(program).bound(bound).reduction(Reduction.NONE).maxRuns(maxRuns).configure(c -> {
            if (last[0] != null) {
                done.add(last[0]);
            }
            Record r = new Record(c.oracle());
            last[0] = r;
            Config base = configure.apply(c);
            return new Config(r, base.fairness(), base.stepLimit(), base.listeners(), base.oldestFirst(), base.timeLimit(), base.busyTime(),
                    base.spinWaits(), base.holding(), base.loops(), base.options(), base.edition()).listening(r);
        }).run();
        if (last[0] != null) {
            done.add(last[0]);
        }
        for (Record r : done) {
            if (!r.cut) {
                check(program, r, configure, tally, name);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int programs = args.length > 0 ? Integer.parseInt(args[0]) : 50;
        int bound = args.length > 1 ? Integer.parseInt(args[1]) : 2;
        String mode = args.length > 2 ? args[2] : "default";
        int first = args.length > 3 ? Integer.parseInt(args[3]) : 0;
        boolean busy = Boolean.getBoolean("busy");
        Tally tally = new Tally();
        if (mode.startsWith("text:")) {
            String text = mode.substring(5);
            check(ToyText.program(text, new boolean[] {busy, false}), bound, 200_000, busy, tally, text);
        } else {
            for (ReductionCampaign.Shape s : ReductionCampaign.shapes(mode)) {
                long before = tally.swaps;
                int beforeFailures = tally.failures.values().stream().mapToInt(Integer::intValue).sum();
                for (int seed = first; seed < first + programs; seed++) {
                    List<List<ReductionCampaign.Insn>> code = ReductionCampaign.code(seed, s);
                    check(ReductionCampaign.program(code, s), bound, 3_000, busy, tally, (s.name() == null ? s.toString() : s.name()) + " seed " + seed + ReductionCampaign.show(code));
                }
                System.out.println((s.name() == null ? s.toString() : s.name()) + ", bound " + bound + ": " + (tally.swaps - before) + " swaps, "
                        + (tally.failures.values().stream().mapToInt(Integer::intValue).sum() - beforeFailures) + " fail");
            }
        }
        System.out.println("in all: " + tally.runs + " runs, " + tally.swaps + " swaps the rule relies on; failures: " + tally.failures);
        tally.first.forEach((kind, shown) -> System.out.println("FIRST " + kind + ": " + shown));
        System.exit(0);
    }
}
