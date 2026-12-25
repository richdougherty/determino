package nz.rd.determino;

import java.lang.management.ManagementFactory;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import nz.rd.determino.interp.Referee;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/**
 * What determino is doing, on standard error, for one who waits and can't tell whether anything has begun: a few plain lines, each with the
 * seconds since the JVM started. Off unless {@code -Ddetermino.log=true}, or {@code DETERMINO_LOG=true} in the environment. It only looks
 * on: a run is the same with it and without.
 */
final class Log {
    private static final long EVERY_NANOS = 5_000_000_000L;
    private static boolean begun;

    private final String program;
    /** Null for a run that is no search. */
    private final Referee search;
    private final Set<String> outcomes = new HashSet<>();
    private int runs;
    private boolean stepped;
    private long said = System.nanoTime();

    private Log(String program, Referee search) {
        this.program = program;
        this.search = search;
    }

    private static boolean on() {
        return Boolean.getBoolean("determino.log") || "true".equalsIgnoreCase(System.getenv("DETERMINO_LOG"));
    }

    /** Null if the log is off. */
    static Log ofRun(String program) {
        return on() ? new Log(program, null).say("run begins: " + program) : null;
    }

    /** Null if the log is off. */
    static Log ofSearch(String program, Referee search, String how, int maxRuns) {
        return on() ? new Log(program, search).say(String.format(Locale.ROOT, "search begins: %s, %s, at most %,d runs", program, how, maxRuns)) : null;
    }

    /** A run of the search begins, with whoever else looks on. */
    Machine.Watch nextRun(Machine.Watch other) {
        runs++;
        if (search != null && search.recordings != null) {
            outcomes.addAll(search.recordings.keySet());
        }
        return Machine.Watch.both(new Machine.Watch() {
            private long steps;

            @Override
            public void before(Machine vm, Supplier<List<Look.Option>> could) {
                steps++;
                if (!stepped) {
                    stepped = true;
                    say("the program's first step");
                }
                if (System.nanoTime() - said >= EVERY_NANOS) {
                    say(search == null ? String.format(Locale.ROOT, "still running: %,d steps", steps)
                            : String.format(Locale.ROOT, "still searching: %,d runs, %d outcomes, step %,d of the next", runs - 1, outcomes.size(), steps));
                }
            }
        }, other);
    }

    void runEnds(Run run) {
        say("run ends: " + run.ending() + String.format(Locale.ROOT, " after %,d steps", run.steps()));
    }

    void searchEnds(int runs, int outcomes, boolean finished) {
        say(String.format(Locale.ROOT, "search ends: %,d runs, %d outcomes, %s", runs, outcomes, finished ? "nothing left to try" : "stopped at its bound"));
    }

    /** An error or a script that can't be followed: it goes on to whoever called. */
    void fails(Throwable why) {
        say("fails: " + program + ": " + why);
    }

    private Log say(String line) {
        synchronized (Log.class) {
            if (!begun) {
                begun = true;
                write(String.format(Locale.ROOT, "0.6, Java %s, %s %s, %d processors, %,d MB", System.getProperty("java.version"), System.getProperty("os.name"),
                        System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory() >> 20));
            }
            write(line);
        }
        said = System.nanoTime();
        return this;
    }

    private static void write(String line) {
        double seconds = (System.currentTimeMillis() - ManagementFactory.getRuntimeMXBean().getStartTime()) / 1000.0;
        System.err.println(String.format(Locale.ROOT, "determino %.1fs  %s", seconds, line));
        System.err.flush();
    }
}
