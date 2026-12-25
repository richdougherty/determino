package nz.rd.determino.guest;

/**
 * A service of the referee's, for programs written to be run by it: the one way a program says where the wall clock
 * may be set (by an administrator, or a time service). On a real JVM it does nothing.
 */
public final class WallClock {
    private WallClock() {}

    /**
     * Here the wall clock may be set forward or back by this many milliseconds, or left (the run's chooser says).
     * System.currentTimeMillis and what reads it see the change; System.nanoTime does not. Returns the change made.
     */
    public static long mayJump(long millis) {
        return 0;
    }
}
