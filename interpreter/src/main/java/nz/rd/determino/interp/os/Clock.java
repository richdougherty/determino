package nz.rd.determino.interp.os;

/**
 * The clocks of the run's own machine (the spec's clocks.md): time passes only when the machine says so.
 *
 * <p>There are two. M counts nanoseconds from the run's start and only goes forward: System.nanoTime reads it (R1,
 * R2). W is the wall clock, M plus an offset that can be set: System.currentTimeMillis reads it, so it may jump or
 * go back (R4) when {@link #setWallBy} is called (a program asks for that where it may happen, through the referee's
 * WallClock service). A wait for a length of time is measured on M (S5); a wait until a date is measured on W as W
 * stood when the wait began (S6 as on Windows; that on Linux and macOS setting W during the wait moves its end is
 * left out).
 *
 * <p>Our reading: each reading of either clock moves M on by one tick of a microsecond, so two readings in a row
 * differ, as they may on a real machine (R1 also lets them be equal; that is left out). A timed wait moves M to its
 * limit when nothing else can happen, so it is never early and is late only by what ran meanwhile (S1; S3; early
 * returns, S2 and S4, are left out, as are Windows' ticks and rounding, S7, and Linux's slack, S8). M starts at 0
 * (R3 lets it start anywhere, below zero too: left out). W starts on a fixed day, so that runs don't differ by the
 * date.
 */
public final class Clock {
    private static final long TICK_NANOS = 1_000;
    private static final long EPOCH_MILLIS = 1_800_000_000_000L;
    private long nanos;
    private long wallAheadNanos;

    public long nanoTime() {
        return nanos += TICK_NANOS;
    }

    public long currentTimeMillis() {
        nanos += TICK_NANOS;
        return wallMillisNow();
    }

    /** W in nanoseconds from a second of the epoch's: what Instant.now asks for. As in HotSpot, -1 if that is 136 years off. */
    public long wallNanosFrom(long second) {
        nanos += TICK_NANOS;
        long wall = EPOCH_MILLIS * 1_000_000 + nanos + wallAheadNanos;
        return Math.abs(Math.floorDiv(wall, 1_000_000_000L) - second) >= 1L << 32 ? -1 : wall - second * 1_000_000_000L;
    }

    /** When the JVM was started, by W as it stood then. */
    public static long startMillis() {
        return EPOCH_MILLIS;
    }

    /** W, without the reading taking time: for the file system's time stamps. */
    public long wallMillisNow() {
        return EPOCH_MILLIS + Math.floorDiv(nanos + wallAheadNanos, 1_000_000);
    }

    /** M, without the reading taking time: for the machine's own book-keeping of waits. */
    public long peekNanos() {
        return nanos;
    }

    public void advanceTo(long deadlineNanos) {
        nanos = Math.max(nanos, deadlineNanos);
    }

    /** Sets the wall clock forward (or, below zero, back). M is not touched. */
    public void setWallBy(long millis) {
        wallAheadNanos += millis * 1_000_000;
    }

    /** Where M will stand when W, if not set again, reads this many milliseconds. */
    public long nanosAtWall(long wallMillis) {
        return (wallMillis - EPOCH_MILLIS) * 1_000_000 - wallAheadNanos;
    }

    public void state(nz.rd.determino.interp.Digest d) {
        d.named("nanoseconds since start").add(nanos).named("wall clock ahead by").add(wallAheadNanos);
    }
}
