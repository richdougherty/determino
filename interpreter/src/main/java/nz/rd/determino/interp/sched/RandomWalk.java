package nz.rd.determino.interp.sched;

import java.util.List;

/** A coin at each choice, the same runs for the same seed. It never says that everything was tried. */
public final class RandomWalk implements Order {
    private final long seed;
    private long runs;

    public RandomWalk(long seed) {
        this.seed = seed;
    }

    @Override
    public String name() {
        return "random walk, seed " + seed;
    }

    @Override
    public Chooser next() {
        return Chooser.random(seed + runs++ * 0x9E3779B97F4A7C15L);
    }

    @Override
    public void ended(List<Trace.Choice> chose) {}

    @Override
    public void startOver() {}

    @Override
    public boolean canHaveAll() {
        return false;
    }
}
