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
 * seconds since the JVM started. All of them with {@code -Ddetermino.log=true}, or {@code DETERMINO_LOG=true} in the environment, and none with
 * {@code false}. Where nothing is said of it, a search or run of more than ten seconds has one line. It only looks on: a run is the same with it
 * and without.
 */
final class Log {
    private static final long EVERY_NANOS = 5_000_000_000L;
    /** When one who didn't ask is told. */
    static long patience = 10_000_000_000L;
    private static boolean begun;

    private final String program;
    /** Null for a run that is no search. */
    private final Referee search;
    private final Set<String> outcomes = new HashSet<>();
    private int runs;
    private boolean stepped;
    private long said = System.nanoTime();

    /** False: not asked for, and it says one line at most. */
    private final boolean all = asked().equalsIgnoreCase("true");
    private boolean told;
    private String atMost = "";

    private Log(String program, Referee search) {
        this.program = program;
        this.search = search;
    }

    private static String asked() {
        String is = System.getProperty("determino.log", System.getenv("DETERMINO_LOG"));
        return is == null ? "" : is;
    }

    private static boolean on() {
        return !asked().equalsIgnoreCase("false");
    }

    /** Null if the log is off. */
    static Log ofRun(String program) {
        return on() ? new Log(program, null).say("run begins: " + program) : null;
    }

    /** Null if the log is off. */
    static Log ofSearch(String program, Referee search, String how, int maxRuns) {
        if (!on()) {
            return null;
        }
        Log log = new Log(program, search);
        log.atMost = String.format(Locale.ROOT, "at most %,d runs", maxRuns);
        return log.say("search begins: " + program + ", " + how + ", " + log.atMost);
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
                if (!all && !told && System.nanoTime() - said >= patience) {
                    told = true;
                    write(String.format(Locale.ROOT, search == null ? "still running %s: %,d steps" : "still searching %s: %,d runs so far of " + atMost + ", " + outcomes.size() + " outcomes", program,
                            search == null ? steps : runs - 1) + " (-Ddetermino.log=true says more, false nothing)");
                }
                if (all && System.nanoTime() - said >= EVERY_NANOS) {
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
        if (!all) {
            return this;
        }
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
