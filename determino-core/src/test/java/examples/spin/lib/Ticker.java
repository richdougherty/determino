package examples.spin.lib;

/**
 * A loop that gets somewhere slowly, on its own: it moves its cursor on once every {@code every} turns. Nothing it
 * changes is read by another thread while it runs.
 */
public final class Ticker {
    private int tick, cursor;

    public int runTo(int end, int every) {
        while (cursor < end) {
            tick++;
            if (tick % every == 0) {
                cursor++;
            }
        }
        return cursor;
    }
}
