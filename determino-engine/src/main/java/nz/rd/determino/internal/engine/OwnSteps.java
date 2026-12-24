package nz.rd.determino.internal.engine;

import java.util.SplittableRandom;
import java.util.function.Supplier;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;

/**
 * {@link Oracle#random} that departs only where the running thread is about to take a step of the program's own, not one
 * in the JDK's code, and leaves the usual order alone elsewhere. A task on a thread pool has some hundred steps of the
 * pool's around a few of its own: spread over all of them, departures nearly never fall between two of the program's.
 * It never switches inside the JDK's code, so it goes beside {@link Oracle#random}, not in its place.
 */
public final class OwnSteps implements Unwatching {
    private final SplittableRandom random;
    private final double departureProbability;
    private final Oracle outcomes;
    private Supplier<Engine.Frames> frames = () -> Engine.Frames.ENGINE;

    public OwnSteps(long seed, double departureProbability) {
        this.random = new SplittableRandom(seed);
        this.departureProbability = departureProbability;
        this.outcomes = Oracle.randomOutcomes(random.nextLong());
    }

    /** Whose code a step is in: the run's layer knows. Asked for each time: the layer comes after the engine. */
    void of(Supplier<Engine.Frames> frames) {
        this.frames = frames;
    }

    @Override
    public int next(Choice.Next c) {
        for (Choice.View v : c.enabled()) {
            if (v.current()) {
                boolean own = v.isThread() && !(v.site() != null && frames.get().inTheJdk(v.site()));
                return own && random.nextDouble() < departureProbability ? 1 + random.nextInt(c.size() - 1) : 0;
            }
        }
        return 0;
    }

    @Override
    public int resolve(Choice.Resolve c) {
        return outcomes.resolve(c);
    }
}
