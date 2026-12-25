package nz.rd.determino.guest;

/**
 * Power failures, for programs written to be run by the referee. There are two ways.
 *
 * <p>In a world where the power may fail at any point (the referee's {@code World}; {@code -Dinterp.world=crash}), the
 * program says nothing. When the power fails, every thread stops and the heap is gone; the file system's model says
 * what the disk keeps. If the program's class has a method {@code static Object recover()}, a new JVM is started on
 * that disk (the clock goes on) and runs it; the run's outcome is "crashed: " and what it returns. Without one the
 * outcome is "crashed".
 *
 * <p>{@link #mayFail} is the older way, for a program that says itself where.
 */
public final class Power {
    private Power() {}

    /**
     * Here the machine may lose power and start again. If it does (the run's chooser says), the files are afterwards
     * what the file system's model says is left; the program itself carries on, as a stand-in for its next start, and
     * returns true. On a real JVM it does nothing.
     */
    public static boolean mayFail() {
        return false;
    }
}
