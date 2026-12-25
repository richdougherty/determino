package nz.rd.determino.internal.engine;

import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;
import nz.rd.determino.run.Choice;

/**
 * Some of a run's agents as they were at a choice ({@link Choice.Next}), each made into a {@link Choice.View} when it
 * is first asked for: most oracles look at few of them, and with many threads making them all was the most of a step.
 * What a view shows that later steps change is taken down when the list is made, so it can be kept, and read once the
 * run has gone on.
 */
final class Views extends AbstractList<Choice.View> implements RandomAccess {
    /** Not the agents themselves, which would keep all of the run: a search keeps these lists long after it. */
    private final Engine.Stack[] agents;
    private final Op[] ops;
    /** What each op is to be joined with ({@link ProgramThread#standing}); null if no agent's is. */
    private Op[] standing;
    /** For each thread about to take a machine agent's step, that agent's id; null if none is. */
    private String[] instead;

    private final Engine.Stack self;
    private final Choice.View[] made;

    /** The first {@code size} of {@code agents}, as {@code self} (null for nobody), the thread at the choice, sees them. */
    static List<Choice.View> of(Engine.Agent[] agents, int size, Engine.Agent self) {
        return size == 0 ? List.of() : new Views(agents, size, self);
    }

    private Views(Engine.Agent[] from, int size, Engine.Agent self) {
        this.self = self == null ? null : self.frames;
        agents = new Engine.Stack[size];
        ops = new Op[size];
        made = new Choice.View[size];
        for (int i = 0; i < size; i++) {
            Engine.Agent a = from[i];
            agents[i] = a.frames;
            if (a instanceof ProgramThread t) {
                if (t.pendsPlainly()) {
                    // Its op as it stands, joined with what it stands aside on only if someone looks.
                    ops[i] = t.pending;
                    if (t.standing != null) {
                        (standing == null ? standing = new Op[size] : standing)[i] = t.standing;
                    }
                } else {
                    ops[i] = t.pending();
                }
                if (t.instead != null && t.instead.enabled()) {
                    (instead == null ? instead = new String[size] : instead)[i] = t.instead.id;
                }
            } else {
                ops[i] = a.pending();
            }
        }
    }

    @Override
    public int size() {
        return agents.length;
    }

    @Override
    public Choice.View get(int i) {
        Choice.View v = made[i];
        if (v == null) {
            Engine.Stack a = agents[i];
            Op op = standing == null || standing[i] == null ? ops[i] : ops[i].and(standing[i]);
            v = new AgentView(a.id, a.name, a.rank, op, a == self, instead == null ? null : instead[i], a);
            made[i] = v;
        }
        return v;
    }
}
