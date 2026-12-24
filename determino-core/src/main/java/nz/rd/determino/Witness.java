package nz.rd.determino;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.run.Choice;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.engine.Steering;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;

/** {@link Order#explaining}'s work. */
final class Witness {
    private Witness() {}

    /** A step that a departure passed over, until it is taken. */
    private static final class Passed {
        final String agent;
        final Op op;
        String racerThread, racerKey;
        int racerOccurrence;
        /** The thread's own last step before it was made to wait, and the first step meanwhile that conflicts with that. */
        final Op before;

        final int beforeOccurrence;
        String staleThread, staleKey;
        int staleOccurrence;

        Passed(String agent, Op op, Op before, int beforeOccurrence) {
            this.agent = agent;
            this.op = op;
            this.before = before;
            this.beforeOccurrence = beforeOccurrence;
        }
    }

    private static String key(Op op) {
        return op.what() + (op.target() == null ? "" : " " + op.target());
    }

    /** The exact step: what it does, to what. */
    private static Script.Condition step(Op op) {
        String what = op.what();
        Object target = op.target();
        String description = key(op);
        return new Script.Condition() {
            @Override
            public boolean test(Choice.View v) {
                return v.what().equals(what) && java.util.Objects.equals(AgentView.of(v).op().target(), target);
            }

            @Override
            public String toString() {
                return description;
            }
        };
    }

    static Order of(Scenario scenario, Schedule schedule) {
        Order order = Order.of();
        List<Passed> waiting = new ArrayList<>();
        Map<String, Integer> counts = new HashMap<>();
        Map<String, Script.Condition> conditions = new HashMap<>();
        Map<String, Op> lastOp = new HashMap<>();
        Map<String, Integer> lastOccurrence = new HashMap<>();
        Oracle replay = Oracle.replay(schedule, false);
        class Watching implements Oracle, Steering {
            @Override
            public List<Schedule.Hold> holds() {
                return Steering.of(replay).holds();
            }

            @Override
            public int next(Choice.Next c) {
                int chosen = replay.next(c);
                Choice.View usual = c.enabled().get(0);
                if (chosen != 0 && usual.isThread()) {
                    waiting.add(new Passed(
                            usual.name(),
                            AgentView.of(usual).op(),
                            lastOp.get(usual.name()),
                            lastOccurrence.getOrDefault(usual.name(), 0)));
                }
                return chosen;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return replay.resolve(c);
            }

            @Override
            public boolean unfair() {
                return Steering.of(replay).unfair();
            }
        }
        Oracle watching = new Watching();
        Engine.Listener listener = v -> {
            if (!v.isThread()) {
                return;
            }
            String key = key(AgentView.of(v).op());
            int occurrence = counts.merge(v.name() + " " + key, 1, Integer::sum);
            for (var it = waiting.iterator(); it.hasNext(); ) {
                Passed p = it.next();
                if (p.agent.equals(v.name())) {
                    it.remove();
                    if (!key.equals(key(p.op))) {
                        continue;
                    }
                    String later = v.name() + " " + key + " #" + occurrence;
                    if (p.racerThread != null) {
                        String earlier = p.racerThread + " " + p.racerKey + " #" + p.racerOccurrence;
                        order.event(
                                earlier,
                                p.racerThread,
                                conditions.get(p.racerThread + " " + p.racerKey),
                                p.racerOccurrence);
                        order.event(later, v.name(), step(AgentView.of(v).op()), occurrence);
                        order.before(earlier, later);
                    }
                    if (p.staleThread != null) {
                        String first = v.name() + " " + key(p.before) + " #" + p.beforeOccurrence;
                        String between = p.staleThread + " " + p.staleKey + " #" + p.staleOccurrence;
                        order.event(first, v.name(), step(p.before), p.beforeOccurrence);
                        order.event(
                                between,
                                p.staleThread,
                                conditions.get(p.staleThread + " " + p.staleKey),
                                p.staleOccurrence);
                        order.event(later, v.name(), step(AgentView.of(v).op()), occurrence);
                        order.before(first, between);
                        order.before(between, later);
                    }
                } else {
                    if (p.racerThread == null && p.op.conflicts(AgentView.of(v).op())) {
                        p.racerThread = v.name();
                        p.racerKey = key;
                        p.racerOccurrence = occurrence;
                        conditions.put(v.name() + " " + key, step(AgentView.of(v).op()));
                    }
                    if (p.staleThread == null && p.before != null && p.before.conflicts(AgentView.of(v).op())) {
                        p.staleThread = v.name();
                        p.staleKey = key;
                        p.staleOccurrence = occurrence;
                        conditions.put(v.name() + " " + key, step(AgentView.of(v).op()));
                    }
                }
            }
            lastOp.put(v.name(), AgentView.of(v).op());
            lastOccurrence.put(v.name(), occurrence);
        };
        Scenario under = scenario.replayedUnder(schedule);
        Outcome o = Sandbox.strict(
                schedule, Engine.run(under.body(), under.config(watching).listening(listener)), under.describe());
        if (o.kind() == Outcome.Kind.DIVERGED) {
            throw new IllegalArgumentException("the schedule doesn't fit the scenario: " + o.detail());
        }
        return order;
    }
}
