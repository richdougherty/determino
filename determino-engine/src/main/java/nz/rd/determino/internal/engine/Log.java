package nz.rd.determino.internal.engine;

import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import nz.rd.determino.run.Schedule;

/**
 * A few plain lines on what determino is at, for when nothing else says how far it came ({@link SystemProperties#LOG}): a
 * JVM on a slow machine, or one that hangs before its first run. Off unless asked for. Every line has the seconds since the
 * JVM started. Only the host's threads write them, so a run is the same with it on.
 */
public final class Log {
    private Log() {}

    static volatile boolean on = SystemProperties.log();
    /** Where the lines go; null for {@code System.err}, as it is when a line is said. */
    static volatile PrintStream to;

    /** After its first run, a JVM's runs and searches in progress have a line this often at most. */
    private static final long EVERY_NANOS = 5_000_000_000L;

    private static boolean begun;
    private static boolean ran;
    private static long lastNanos;
    private static String program;

    public static boolean on() {
        return on;
    }

    /** Says {@code what}, if the log is on; the first time after a line on the JVM and the machine. */
    public static synchronized void say(String what) {
        if (!on) {
            return;
        }
        if (!begun) {
            begun = true;
            Runtime r = Runtime.getRuntime();
            line(Schedule.ENGINE + ", Java " + Runtime.version() + ", " + System.getProperty("os.name") + " "
                    + System.getProperty("os.arch") + ", " + r.availableProcessors() + " processors, "
                    + (r.maxMemory() >> 20) + " MB");
        }
        lastNanos = System.nanoTime();
        line(what);
    }

    /** Names the program that the next runs are of, unless the last one said is the same. */
    public static synchronized void program(String name) {
        if (on && !name.equals(program)) {
            program = name;
            say("the program is " + name);
        }
    }

    /** Whether a run that begins now has its lines: the JVM's first, and then one now and then. */
    static synchronized boolean ofThisRun() {
        if (!on || ran && !due()) {
            return false;
        }
        ran = true;
        return true;
    }

    /** Whether it is some seconds since the last line. */
    static synchronized boolean due() {
        return on && System.nanoTime() - lastNanos >= EVERY_NANOS;
    }

    private static void line(String what) {
        // No String.format: it would load what a program's own first use of it should.
        long tenths = Math.max(0, System.currentTimeMillis() - ManagementFactory.getRuntimeMXBean().getStartTime()) / 100;
        PrintStream err = to == null ? System.err : to;
        err.println("determino " + tenths / 10 + "." + tenths % 10 + "s  " + what);
        err.flush();
    }

    /** As in a new JVM, for tests. */
    static synchronized void reset(boolean on, PrintStream to) {
        Log.on = on;
        Log.to = to;
        begun = false;
        ran = false;
        program = null;
    }
}
