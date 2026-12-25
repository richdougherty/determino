package nz.rd.determino.interp.sched;

import java.util.List;

/**
 * A coin at each choice, the same runs for the same seed. In every second run whoever did the last step mostly does the next one too: a
 * fault that needs one thread to go far while another stands still is rare where each step is anybody's. It never says that everything was tried.
 */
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
        long of = seed + runs++ * 0x9E3779B97F4A7C15L;
        return runs % 2 == 0 ? new Staying(of) : Chooser.random(of);
    }

    @Override
    public void ended(List<Trace.Choice> chose) {}

    @Override
    public void startOver() {}

    @Override
    public boolean canHaveAll() {
        return false;
    }

    /** Four times in five the same one goes on, if it can. */
    private static final class Staying implements Chooser {
        private final java.util.Random random;
        private long last = Long.MIN_VALUE;

        Staying(long seed) {
            random = new java.util.Random(seed);
        }

        @Override
        public int choose(String kind, int n) {
            return random.nextInt(n);
        }

        @Override
        public int next(List<Long> actors) {
            int same = actors.indexOf(last);
            int pick = same >= 0 && random.nextInt(5) != 0 ? same : Chooser.super.next(actors);
            last = actors.get(pick);
            return pick;
        }
    }
}
