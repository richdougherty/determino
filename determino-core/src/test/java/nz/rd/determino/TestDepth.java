package nz.rd.determino;

/**
 * How deep the build's exhaustive tests search: {@code -Ddetermino.test.depth=smoke} or {@code normal} (the default).
 *
 * <p>An exhaustive test shows that no schedule within a bound gives an outcome (∀s ¬), by trying them all; a witness
 * test shows that one does (∃s), by going straight to a schedule. Exhaustive tests are the costly ones. At
 * {@code smoke} depth each of their searches makes at most {@link #SMOKE_RUNS} runs: the first runs of the full
 * search, in its order. That checks the test runs and finds nothing early, not that nothing is there: a smoke pass
 * reads as "ran", and the full depth is still run before a branch is merged (AGENTS.md).
 */
public final class TestDepth {
    /** The most runs one search of an exhaustive test makes at smoke depth. */
    public static final int SMOKE_RUNS = 300;

    private TestDepth() {}

    /** Whether this build's exhaustive tests search at smoke depth. */
    public static boolean smoke() {
        String depth = System.getProperty("determino.test.depth", "normal");
        return switch (depth) {
            case "smoke" -> true;
            case "normal" -> false;
            default -> throw new IllegalArgumentException(
                    "-Ddetermino.test.depth=" + depth + ": takes smoke or normal");
        };
    }

    /** {@code full}, or at most {@link #SMOKE_RUNS} at smoke depth. */
    public static int maxRuns(int full) {
        return smoke() ? Math.min(full, SMOKE_RUNS) : full;
    }
}
