package nz.rd.determino.run;

/**
 * Where a search departs among a thread's repeated steps: a step the thread took the turn before as well (the same
 * step, at the same place), with nothing changed since and no other thread having stepped. A loop waiting for
 * another thread repeats its steps until that thread gets in; each repeat is a point it could get in, and under
 * {@link #EVERY} each is a run of its own, so a loop that goes round until the step limit makes a run per step.
 * The other settings try only some of them, and the last. A write, a different step, or another thread's step
 * ends the repeats: what a loop does that anything could see is always a point to depart at. Time that passes
 * while the thread spins doesn't: where another thread sleeps, a loop goes round thousands of times.
 *
 * <p>What sampling can miss: an outcome that depends on exactly how many times the loop went round before the
 * other thread got in (its private count, used after the loop: {@code if (tries == 13)}). An outcome on one side
 * or the other of a limit ({@code tries < 37}) is found, from a repeat on each side. {@link SearchResult#spinsSkipped}
 * says how many points a search left out.
 */
public enum Spins {
    /** Every repeat: a run for every count a loop could reach before the other thread gets in. */
    EVERY,
    /**
     * The 1st, 2nd, 3rd, 5th, 8th, 13th, … repeat, and the last: dense where loops' limits mostly are. The
     * default.
     */
    FIBONACCI,
    /** The 1st, 2nd, 4th, 8th, … repeat, and the last. */
    DOUBLING;

    /** Whether the search departs at the {@code n}th repeat in a row (1 for a step that isn't one). */
    public boolean tries(long n) {
        return switch (this) {
            case EVERY -> true;
            case DOUBLING -> (n & (n - 1)) == 0;
            case FIBONACCI -> fibonacci(n);
        };
    }

    private static boolean fibonacci(long n) {
        long a = 1, b = 2;
        while (a < n) {
            long c = a + b;
            a = b;
            b = c;
        }
        return a == n;
    }
}
