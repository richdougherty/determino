package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;

/**
 * Tests what every search relies on: the order of two steps that don't conflict can't matter ({@link Op}). It makes a run at
 * random, and then the run again with two neighbouring steps of different agents the other way round, if nothing that either
 * declared or touched after it conflicts with the other's. All that follows must be as it was: who can step, what each choice
 * offers, and how the run ends. If not, something that threads share isn't told.
 */
public final class Swaps {
    /** Two steps whose order made a difference though they told of nothing they share. */
    public record Found(String first, String second, String difference) {
        @Override
        public String toString() {
            return first + " | " + second + " | " + difference;
        }
    }

    /** How many pairs were tried, and what was found. */
    public record Result(int pairs, List<Found> found) {}

    /** One step of a run: who could step, if there was a choice (else null), who did, what it touched and how it turned out. */
    private static final class Step {
        final Choice.View agent;
        final Map<String, String> enabled;
        final List<Integer> options = new ArrayList<>();
        /** What each choice of how it turned out offered: a run takes the first, so an option more would show nowhere else. */
        final List<String> offered = new ArrayList<>();
        Op did;

        Step(Choice.View agent, Map<String, String> enabled) {
            this.agent = agent;
            this.enabled = enabled;
            this.did = agent == null ? Op.local("start") : AgentView.of(agent).op();
        }

        boolean lazy() {
            return AgentView.of(agent).rank() == Engine.Rank.LAZY;
        }

        @Override
        public String toString() {
            return agent + (did.touchCount() > AgentView.of(agent).op().touchCount() ? " touching " + did.touchCount() : "");
        }
    }

    /** A run: at random, or as {@code plan} says, as far as it can be followed. */
    private static final class Run implements Oracle, Engine.Listener {
        final SplittableRandom random;
        final Oracle outcomes;
        final List<Step> plan;
        final List<Step> steps = new ArrayList<>(List.of(new Step(null, null)));
        private Map<String, String> enabled;
        String difference;

        Run(SplittableRandom random, List<Step> plan) {
            this.random = random;
            this.outcomes = random == null ? null : Oracle.random(random.nextLong(), 0);
            this.plan = plan;
        }

        @Override
        public int next(Choice.Next c) {
            enabled = new TreeMap<>();
            for (Choice.View v : c.enabled()) {
                enabled.put(v.id(), v.toString());
            }
            if (plan == null) {
                return random.nextInt(3) == 0 ? random.nextInt(c.size()) : 0;
            }
            Step planned = planned("choice among " + enabled.keySet());
            if (planned.enabled != null && !planned.enabled.keySet().equals(enabled.keySet())) {
                throw differs("could step: " + planned.enabled + ", now " + enabled);
            }
            for (int i = 0; i < c.size(); i++) {
                if (c.enabled().get(i).id().equals(planned.agent.id())) {
                    return i;
                }
            }
            throw differs(planned.agent + " can't step; " + enabled + " can");
        }

        private Step planned(String now) {
            if (steps.size() >= plan.size()) {
                throw differs("the run was over, now a " + now);
            }
            return plan.get(steps.size());
        }

        private Engine.Prune differs(String what) {
            difference = what;
            return new Engine.Prune();
        }

        private static String offer(Choice.Resolve c) {
            return c.what() + " of " + c.options();
        }

        @Override
        public int resolve(Choice.Resolve c) {
            Step now = steps.getLast();
            int option;
            if (plan == null) {
                option = outcomes.resolve(c);
            } else {
                List<Integer> planned = plan.get(steps.size() - 1).options;
                if (now.options.size() >= planned.size() || planned.get(now.options.size()) >= c.size()) {
                    throw differs(now.agent + " has another choice: " + c.what() + " of " + c.options());
                }
                String before = plan.get(steps.size() - 1).offered.get(now.options.size());
                if (!before.equals(offer(c))) {
                    throw differs(now.agent + " had a choice " + before + ", now " + offer(c));
                }
                option = planned.get(now.options.size());
            }
            now.offered.add(offer(c));
            now.options.add(option);
            return option;
        }

        @Override
        public void onStep(Choice.View agent) {
            if (plan != null && !planned("step of " + agent).agent.id().equals(agent.id())) {
                throw differs("then came " + plan.get(steps.size()).agent + ", now " + agent);
            }
            if (plan != null && plan.get(steps.size()).enabled != null && enabled == null) {
                throw differs("could step: " + plan.get(steps.size()).enabled + ", now only " + agent);
            }
            steps.add(new Step(agent, enabled));
            enabled = null;
        }

        @Override
        public void unseen(Op touches) {
            Step last = steps.getLast();
            last.did = last.did.and(touches);
        }
    }

    private Swaps() {}

    /** Tries at most {@code pairs} pairs of one random run of {@code program}. */
    public static Result of(Body program, UnaryOperator<Config> configure, long seed, int pairs) {
        SplittableRandom random = new SplittableRandom(seed);
        Run first = new Run(random, null);
        Outcome outcome = Engine.run(program, config(configure, first));
        if (outcome.kind() == Outcome.Kind.STEP_LIMIT || outcome.kind() == Outcome.Kind.TIME_LIMIT) {
            return new Result(0, List.of());
        }
        List<Integer> able = new ArrayList<>();
        for (int i = 1; i + 1 < first.steps.size(); i++) {
            Step a = first.steps.get(i), b = first.steps.get(i + 1);
            if (a.enabled != null
                    && !a.agent.id().equals(b.agent.id())
                    && b.agent.toString().equals(a.enabled.get(b.agent.id()))
                    && !a.lazy()
                    && !b.lazy()
                    && !a.did.conflicts(b.did)) {
                able.add(i);
            }
        }
        List<Found> found = new ArrayList<>();
        int tried = 0;
        for (; tried < pairs && !able.isEmpty(); tried++) {
            int i = able.remove(random.nextInt(able.size()));
            List<Step> plan = new ArrayList<>(first.steps);
            Step a = plan.get(i), b = plan.get(i + 1);
            Step sooner = new Step(b.agent, a.enabled), later = new Step(a.agent, null);
            sooner.options.addAll(b.options);
            sooner.offered.addAll(b.offered);
            later.options.addAll(a.options);
            later.offered.addAll(a.offered);
            plan.set(i, sooner);
            plan.set(i + 1, later);
            Run second = new Run(null, plan);
            Outcome again = Engine.run(program, config(configure, second));
            String difference = second.difference != null
                    ? second.difference
                    : Explorer.ending(outcome).equals(Explorer.ending(again)) ? null : "ended " + outcome.label() + ", now " + again.label();
            if (difference != null) {
                found.add(new Found(a.toString(), b.toString(), difference));
            }
        }
        return new Result(tried, found);
    }

    private static Config config(UnaryOperator<Config> configure, Run run) {
        Config c = configure.apply(new Config(run));
        return c.fairness(new Engine.Fairness(
                        Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, c.fairness().maxPause(), c.fairness().spin()))
                .listeningFirst(run);
    }
}
