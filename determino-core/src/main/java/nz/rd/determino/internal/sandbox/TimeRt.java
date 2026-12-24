package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;

/**
 * Hooks for the program's clocks and timed waits: {@code System.nanoTime} and {@code currentTimeMillis} read the run's
 * virtual clock ({@link Time}); {@code Thread.sleep} and {@code TimeUnit}'s sleeps and timed waits take virtual time.
 */
public final class TimeRt {
    private TimeRt() {}

    public static long nanoTime() {
        Ctx c = ctx();
        return Machine.of(c).time.nanoTime(c);
    }

    /** When a run starts, by its wall clock: 2000-01-01, UTC. */
    static final long EPOCH_MILLIS = 946_684_800_000L;

    @InsteadOf(value = "java.lang.System.nanoTime", in = InsteadOf.Code.ALL, site = true)
    public static long nanoTime(int site) {
        Ctx c = ctx();
        return Machine.of(c).time.nanoTime(c, site);
    }

    @InsteadOf(value = "java.lang.System.currentTimeMillis", in = InsteadOf.Code.ALL, site = true)
    public static long currentTimeMillis(int site) {
        return EPOCH_MILLIS + nanoTime(site) / 1_000_000;
    }

    public static long currentTimeMillis() {
        return EPOCH_MILLIS + nanoTime() / 1_000_000;
    }

    @InsteadOf(value = "java.lang.Thread.sleep", in = InsteadOf.Code.ALL, subclasses = true)
    public static void sleep(long millis) throws InterruptedException {
        Ctx c = ctx();
        Machine.of(c).threads.sleep(c, timeout(millis));
    }

    @InsteadOf(value = "java.lang.Thread.sleep", in = InsteadOf.Code.ALL, subclasses = true)
    public static void sleep(long millis, int nanos) throws InterruptedException {
        sleep(roundedUp(millis, nanos));
    }

    /** As the JDK's {@code sleep}, {@code wait} and {@code join}: a negative timeout is refused, before anything else. */
    static long timeout(long millis) {
        if (millis < 0) {
            throw new IllegalArgumentException("timeout value is negative");
        }
        return millis;
    }

    /**
     * As the JDK's {@code sleep}, {@code wait} and {@code join} with nanoseconds: a negative timeout, or nanoseconds
     * outside a millisecond, refused; a part of a millisecond rounded up, but not past the longest timeout there is.
     */
    static long roundedUp(long millis, int nanos) {
        timeout(millis);
        if (nanos < 0 || nanos > 999_999) {
            throw new IllegalArgumentException("nanosecond timeout value out of range");
        }
        return nanos > 0 && millis < Long.MAX_VALUE ? millis + 1 : millis;
    }

    /** As the JDK's: nothing for a negative duration; a part of a millisecond rounded up, as {@code sleep(ms, ns)}. */
    @InsteadOf(value = "java.lang.Thread.sleep", in = InsteadOf.Code.ALL, subclasses = true)
    public static void sleep(java.time.Duration d) throws InterruptedException {
        if (!d.isNegative()) {
            sleep(
                    d.compareTo(java.time.Duration.ofNanos(Long.MAX_VALUE)) > 0
                            ? Long.MAX_VALUE / 1_000_000
                            : d.toMillis() + (d.toNanosPart() % 1_000_000 != 0 ? 1 : 0));
        }
    }

    /** {@code TimeUnit.sleep} left outside: as the JDK's, a {@code Thread.sleep} if the timeout is positive. */
    @InsteadOf(value = "java.util.concurrent.TimeUnit#sleep", in = InsteadOf.Code.ALL)
    public static void timeUnit_sleep(java.util.concurrent.TimeUnit unit, long timeout) throws InterruptedException {
        if (timeout > 0) {
            sleep(millisRoundedUp(unit, timeout));
        }
    }

    /** {@code TimeUnit.timedWait} left outside: an {@code Object.wait} if the timeout is positive (else nothing, not even a monitor check). */
    @InsteadOf(value = "java.util.concurrent.TimeUnit#timedWait", in = InsteadOf.Code.ALL)
    public static void timeUnit_timedWait(java.util.concurrent.TimeUnit unit, Object o, long timeout)
            throws InterruptedException {
        if (timeout > 0) {
            MonitorsRt.objWait(o, millisRoundedUp(unit, timeout));
        }
    }

    /** {@code TimeUnit.timedJoin} left outside: a {@code Thread.join} if the timeout is positive. */
    @InsteadOf(value = "java.util.concurrent.TimeUnit#timedJoin", in = InsteadOf.Code.ALL)
    public static void timeUnit_timedJoin(java.util.concurrent.TimeUnit unit, Thread t, long timeout)
            throws InterruptedException {
        if (timeout > 0) {
            ThreadsRt.threadJoin(t, millisRoundedUp(unit, timeout));
        }
    }

    /** A positive timeout in whole milliseconds, a part of one rounded up (as the hooks for {@code sleep(ms, ns)} do). */
    private static long millisRoundedUp(java.util.concurrent.TimeUnit unit, long timeout) {
        long ms = unit.toMillis(timeout);
        return ms == Long.MAX_VALUE || unit.toNanos(timeout) % 1_000_000 == 0 ? ms : ms + 1;
    }
}
