package nz.rd.determino.world;

/**
 * A replay in parts of a world's history, which records races, stale loads, or accesses. {@link World#analyze} starts one. A long
 * replay can show its progress or be abandoned, and one replay serves several questions:
 *
 * <pre>{@code
 * try (Analysis analysis = world.analyze(new AnalysisOptions().races().staleLoads())) {
 *     while (!analysis.advance(1_000_000)) {
 *         System.out.println(analysis.steps() + " of " + analysis.totalSteps() + " steps");
 *     }
 *     analysis.world().races().forEach(System.out::println);
 * }
 * }</pre>
 */
public final class Analysis implements AutoCloseable {
    private final World handle;
    private World world;

    /** The handle is a number for the replay, kept and closed as a world's. */
    Analysis(World handle) {
        this.handle = handle;
    }

    /**
     * Replays about this many more steps, up to a point where every thread has had its turn.
     *
     * @return whether the replay is complete
     */
    public boolean advance(long steps) {
        if (steps < 1) {
            throw new IllegalArgumentException("steps must be positive");
        }
        closeWorld();
        return Boolean.parseBoolean(handle.ask("advance", steps).get(0));
    }

    /** Returns the number of steps replayed so far. */
    public long steps() {
        return Long.parseLong(handle.ask("progress").get(0));
    }

    /** Returns the number of steps in the history. */
    public long totalSteps() {
        return Long.parseLong(handle.ask("progress").get(1));
    }

    public boolean isDone() {
        return steps() == totalSteps();
    }

    /**
     * Returns a world at the point that the replay has reached, without a history. Its {@link World#races}, {@link World#potentialRaces},
     * {@link World#lostUpdates}, {@link World#staleLoads}, {@link World#leakedFiles}, {@link World#lockOrderInversions}, {@link World#missedNotifications}, {@link World#unsyncedOutputs} and {@link World#accessLog} (with the same places) return what the replay has
     * recorded. It is closed by the next {@link #advance} and with this analysis.
     */
    public World world() {
        if (world == null) {
            world = new World(handle.ask("result"));
        }
        return world;
    }

    private void closeWorld() {
        if (world != null) {
            world.close();
            world = null;
        }
    }

    @Override
    public void close() {
        closeWorld();
        handle.close();
    }
}
