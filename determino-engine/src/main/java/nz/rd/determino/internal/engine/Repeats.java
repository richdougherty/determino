package nz.rd.determino.internal.engine;

import java.util.HashMap;
import java.util.Map;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Spins;

/**
 * How many times in a row the thread that steps has taken each step since anything changed or another agent stepped, but
 * for the spinners' turn ({@link Spins}): that lets the thread go round again, a little later, and is a repeat as
 * the thread's own steps are.
 */
final class Repeats {
    /** Whether anyone asks. */
    private final boolean kept;
    /** The agent that took the last step. */
    private String repeating;

    private final Map<Op, Long> times = new HashMap<>();

    Repeats(boolean kept) {
        this.kept = kept;
    }

    void step(Choice.View agent) {
        if (!kept) {
            return;
        }
        Op op = AgentView.of(agent).op();
        boolean turn = agent.id().equals(SpinTurn.ID);
        if (!turn && (!agent.id().equals(repeating) || op.changesAnything())) {
            times.clear();
            repeating = agent.id();
        }
        if (turn || !op.changesAnything()) {
            times.merge(op, 1L, Long::sum);
        }
    }

    /** Which repeat {@code next}'s step would be: 1 if it isn't one. */
    long of(Choice.View next) {
        return !times.isEmpty() && (next.id().equals(repeating) || next.id().equals(SpinTurn.ID))
                ? times.getOrDefault(AgentView.of(next).op(), 0L) + 1
                : 1;
    }
}
