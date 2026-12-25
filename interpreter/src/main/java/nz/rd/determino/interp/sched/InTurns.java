package nz.rd.determino.interp.sched;

import java.util.List;

/**
 * Depth first, and random orders between its runs: at first every second run, after {@link #MANY} one in ten. Depth first stays long with
 * the ends of its first run, and random orders see something of everywhere early; what depth first still has to try is the same as
 * without them. It is over when depth first is.
 */
public final class InTurns implements Order {
    private static final int MANY = 400;

    private final DepthFirst deep = new DepthFirst();
    private final RandomWalk walk;
    private int runs;
    /** Whether the next run, or the one now made, is a depth-first one. */
    private boolean deeply = true;

    public InTurns(long seed) {
        this.walk = new RandomWalk(seed);
    }

    @Override
    public String name() {
        return "depth first, with random orders between";
    }

    @Override
    public Chooser next() {
        Chooser along = deep.next();
        if (along == null) {
            return null;
        }
        runs++;
        deeply = runs % (runs <= MANY ? 2 : 10) != 0;
        return deeply ? along : walk.next();
    }

    @Override
    public void ended(List<Trace.Choice> chose) {
        if (deeply) {
            deep.ended(chose);
        }
    }

    /** The turns go on where they were, so that a search that starts over again and again sees new random orders each time. */
    @Override
    public void startOver() {
        deep.startOver();
    }

    @Override
    public boolean canHaveAll() {
        return true;
    }

    @Override
    public boolean depthFirst() {
        return deeply;
    }
}
