package nz.rd.determino.internal.engine;

import java.util.function.Supplier;
import nz.rd.determino.run.Choice;

/** The engine's {@link Choice.View}: every view is one. */
public record AgentView(
        String id,
        String name,
        Engine.Rank rank,
        Op op,
        boolean current,
        String instead,
        Supplier<StackTraceElement[]> frames)
        implements Choice.View {
    /** {@code v}, with what the engine and the layer above know of it: its op and its rank. */
    public static AgentView of(Choice.View v) {
        return (AgentView) v;
    }

    @Override
    public boolean isThread() {
        return rank == Engine.Rank.THREAD;
    }

    @Override
    public String what() {
        return op.what();
    }

    @Override
    public String site() {
        return op.site();
    }

    @Override
    public String step() {
        return op.toString();
    }

    @Override
    public StackTraceElement[] stack() {
        return frames.get();
    }

    @Override
    public String toString() {
        return name + " (" + op + ")";
    }
}
