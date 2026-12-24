package nz.rd.determino;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import nz.rd.determino.internal.host.JdkSupport;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Spins;

/**
 * Runs a program's {@code main} in the sandbox from the command line:
 *
 * <pre>java -jar determino-core-VERSION-cli.jar [options] com.example.Main args...</pre>
 *
 * <ul>
 *   <li>{@code -cp PATH}: where the program's classes are (else determino's own class path), as the {@code java}
 *       launcher takes it: directories, jar files, and {@code dir/*} for every jar in a directory</li>
 *   <li>{@code --seed N}: a random schedule from seed {@code N} (else the usual one); {@code --seeds K} tries seeds
 *       {@code N} to {@code N+K-1} and stops at the first run whose exit status isn't 0. A line on standard error
 *       names each run's seed and how it ended; the output printed is the last run's, the one that stopped them if
 *       one did</li>
 *   <li>{@code --explore BOUND}: every run within {@code BOUND} departures from the usual one, each outcome once;
 *       {@code --max-runs N} stops the search after {@code N} runs; {@code --spins every|fibonacci|doubling} where it
 *       departs among a thread's repeated steps ({@link Spins}, fibonacci unless said)</li>
 *   <li>{@code --replay SCHEDULE}: the run that schedule describes: as printed (on one line, each line break
 *       {@code \n}), or a file holding its text form</li>
 *   <li>{@code --memory-model MODEL}: {@code sequential}, {@code x86-64}, {@code arm64}, {@code jmm}, {@code arm32} or
 *       {@code power}
 *       ({@link MemoryModel}); not given, the edition's own model</li>
 *   <li>{@code --edition NAME}: {@code latest} (the default), {@code 2026-12-minimal}, {@code 2026-12-typical} or
 *       {@code 2026-12-maximal} ({@link Edition}); {@code --with} and {@code --without} win over it</li>
 *   <li>{@code --with RULE}, {@code --without NAME[(SCOPE)]}: any {@link Option} by name, on ({@code --with hoistedReads})
 *       or off ({@code --without spinHeuristic}), or with a value ({@code --with processors=4}), for every class or for
 *       a scope ({@code --with hoistedReads(com.acme.**)=false}); each may be given
 *       more than once, applied in order</li>
 *   <li>{@code --step-limit N}, {@code --time-limit DURATION} ({@code 500ms}, {@code 2s}): {@link Sandbox#stepLimit},
 *       {@link Sandbox#timeLimit}</li>
 *   <li>{@code --treat SCOPE=PRESET}: {@link Sandbox#treat} ({@code --treat 'java.util.concurrent.*=UNDER_TEST'}); may be
 *       given more than once</li>
 *   <li>{@code --spin-loop LOOP}, {@code --working-loop LOOP}: a loop that is a spin, or work
 *       ({@link Sandbox#spinLoop}, {@link Sandbox#workingLoop}; each may be given more than once);
 *       {@code --aggressive-spins LOOPS}: aggressive detection there ({@link Sandbox#aggressiveSpins})</li>
 *   <li>{@code -h}, {@code --help}: this, and nothing run</li>
 * </ul>
 *
 * A run prints what the program printed; one that doesn't finish, or in which a thread died of an exception
 * nothing caught, prints that on standard error, with the options it ran under ({@link Sandbox#describe}) and its
 * schedule, to replay. A search prints the options on its count's line; a replay of a schedule recorded under other
 * options warns on standard error first.
 *
 * <p>The exit status says how the run ended, a status for each way:
 * <table>
 *   <caption>Exit status</caption>
 *   <tr><td>0</td><td>the run finished, or the program called {@code System.exit(0)}, and no thread died of an
 *       uncaught exception</td></tr>
 *   <tr><td>1</td><td>the program called {@code System.exit} with another status (which standard error gives):
 *       the program's own failure, whatever its number</td></tr>
 *   <tr><td>2</td><td>a usage error: nothing was run</td></tr>
 *   <tr><td>3</td><td>{@code THREW}: the main thread threw</td></tr>
 *   <tr><td>4</td><td>a thread other than main died of an uncaught exception (the run otherwise finished, or exited 0)</td></tr>
 *   <tr><td>5</td><td>{@code DEADLOCK}</td></tr>
 *   <tr><td>6</td><td>{@code LOST_CONTROL}</td></tr>
 *   <tr><td>7</td><td>{@code TIME_LIMIT}</td></tr>
 *   <tr><td>8</td><td>{@code STEP_LIMIT}</td></tr>
 *   <tr><td>9</td><td>{@code UNSUPPORTED}</td></tr>
 *   <tr><td>10</td><td>{@code DIVERGED}: a replay that didn't fit its schedule</td></tr>
 *   <tr><td>11</td><td>{@code PRUNED}: the run was discarded</td></tr>
 *   <tr><td>12</td><td>{@code CONCURRENT_USE}: two threads used an object that isn't thread-safe at once</td></tr>
 *   <tr><td>13</td><td>determino's own failure once runs had begun; standard error has the trace</td></tr>
 * </table>
 * How the run ended comes first: a deadlock after a thread died is 5. With {@code --seeds}, the status is the
 * first run's that isn't 0; with {@code --explore}, the first outcome's, in the order printed, that isn't 0.
 * A program's own non-zero status is 1, not itself, so that it can't be taken for one of determino's. So is a
 * failure of determino's own before anything ran (a JDK it doesn't support, a class path entry that isn't a path): 2,
 * with the reason on standard error.
 */
public final class Cli {
    private Cli() {}

    /** Exit statuses: see the class's documentation. */
    static final int OK = 0,
            EXITED = 1,
            USAGE_ERROR = 2,
            THREW = 3,
            UNCAUGHT = 4,
            DEADLOCK = 5,
            LOST_CONTROL = 6,
            TIME_LIMIT = 7,
            STEP_LIMIT = 8,
            UNSUPPORTED = 9,
            DIVERGED = 10,
            PRUNED = 11,
            CONCURRENT_USE = 12,
            FAILED = 13;

    public static void main(String[] argv) {
        System.exit(run(argv, System.out, System.err));
    }

    /** A command line that can't be run: said with the usage, exit status 2. */
    private static final class UsageError extends RuntimeException {
        UsageError(String message) {
            super(message);
        }
    }

    static int run(String[] argv, java.io.PrintStream out, java.io.PrintStream err) {
        try {
            return runChecked(argv, out, err);
        } catch (UsageError e) {
            return usage(err, e.getMessage());
        } catch (JdkSupport.Unsupported e) {
            // Nothing ran on a JVM determino can't vouch for: the reason, and no stack trace.
            err.println(e.getMessage());
            return USAGE_ERROR;
        } catch (Ran e) {
            // Determino's own failure once runs had begun: not 2, which says nothing ran, nor 1, the program's.
            err.println("determino: failed after runs began: " + e.getCause());
            e.getCause().printStackTrace(err);
            return FAILED;
        } catch (RuntimeException | Error e) {
            // Nothing ran: determino's own failure, or the command line's in a form it didn't check for. Not 1, which
            // is the program's; the trace says what happened.
            err.println("determino: " + e);
            e.printStackTrace(err);
            return USAGE_ERROR;
        }
    }

    /** Determino's own failure (the cause) once the first run had begun: exit status {@link #FAILED}. */
    private static final class Ran extends RuntimeException {
        Ran(Throwable cause) {
            super(cause);
        }
    }

    private static int runChecked(String[] argv, java.io.PrintStream out, java.io.PrintStream err) {
        List<URL> classpath = new ArrayList<>();
        Long seed = null;
        Integer runs = null;
        Integer explore = null;
        Integer maxRuns = null;
        Spins spins = null;
        String replay = null;
        MemoryModel memory = null;
        Edition edition = null;
        // Each option as Option.with (+) or Option.without (-) takes it, in order, after the flag that gave it.
        List<String[]> options = new ArrayList<>();
        List<String> spinLoops = new ArrayList<>(), workingLoops = new ArrayList<>(), aggressive = new ArrayList<>();
        int i = 0;
        for (; i < argv.length && argv[i].startsWith("-"); i++) {
            String option = argv[i];
            switch (option) {
                case "-h", "--help" -> {
                    out.println(USAGE);
                    return 0;
                }
                case "-cp", "--classpath" -> {
                    for (String entry : value(argv, ++i, option).split(java.io.File.pathSeparator)) {
                        // Only a last component that is * alone is a wildcard, as for the java launcher: lib/foo*
                        // is the path it names. On Windows the launcher takes dir\* and dir/* alike.
                        if (entry.equals("*") || entry.endsWith(java.io.File.separator + "*") || entry.endsWith("/*")) {
                            classpath.addAll(jars(entry.substring(0, entry.length() - 1), option));
                        } else if (!entry.isEmpty()) {
                            classpath.add(url(entry, option));
                        }
                    }
                }
                case "--seed" -> seed = number(argv, ++i, option);
                case "--seeds" -> {
                    runs = Math.toIntExact(positive(number(argv, ++i, option), option));
                    if (runs == 0) {
                        throw new UsageError("--seeds 0: nothing to run");
                    }
                }
                case "--max-runs" -> {
                    maxRuns = Math.toIntExact(positive(number(argv, ++i, option), option));
                    if (maxRuns == 0) {
                        throw new UsageError("--max-runs 0: nothing to run");
                    }
                }
                case "--explore" -> explore = Math.toIntExact(positive(number(argv, ++i, option), option));
                case "--spins" -> {
                    String name = value(argv, ++i, option);
                    try {
                        spins = Spins.valueOf(name.toUpperCase(java.util.Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        throw new UsageError("--spins " + name + ": takes every, fibonacci or doubling");
                    }
                }
                case "--replay" -> {
                    replay = value(argv, ++i, option);
                    if (replay.isEmpty()) {
                        // An empty schedule is the usual order: run by accident, without a word.
                        throw new UsageError("--replay needs a schedule, as printed or a file holding one");
                    }
                }
                case "--memory-model" -> {
                    String name = value(argv, ++i, option);
                    MemoryModel m;
                    try {
                        m = MemoryModel.named(name);
                    } catch (IllegalArgumentException e) {
                        throw new UsageError("--memory-model " + e.getMessage().replace("no memory model ", ""));
                    }
                    if (memory != null && memory != m) {
                        throw new UsageError(
                                "--memory-model " + memory.flag() + " and " + m.flag() + ": choose one memory model");
                    }
                    memory = m;
                }
                case "--edition" -> {
                    String name = value(argv, ++i, option);
                    try {
                        edition = Edition.named(name);
                    } catch (IllegalArgumentException e) {
                        throw new UsageError("--edition " + name + ": " + Edition.names());
                    }
                }
                case "--with" -> options.add(new String[] {option, "+" + value(argv, ++i, option)});
                case "--without" -> options.add(new String[] {option, "-" + value(argv, ++i, option)});
                case "--step-limit" -> options.add(new String[] {option, "+stepLimit=" + value(argv, ++i, option)});
                case "--time-limit" -> options.add(new String[] {option, "+timeLimit=" + value(argv, ++i, option)});
                case "--treat" -> options.add(new String[] {option, "=" + value(argv, ++i, option)});
                case "--spin-loop", "--working-loop", "--aggressive-spins" -> {
                    String loop = value(argv, ++i, option);
                    try {
                        nz.rd.determino.internal.sandbox.LoopRules.check(loop);
                    } catch (IllegalArgumentException e) {
                        throw new UsageError(option + ": " + e.getMessage());
                    }
                    (option.equals("--spin-loop")
                                    ? spinLoops
                                    : option.equals("--working-loop") ? workingLoops : aggressive)
                            .add(loop);
                }
                default -> throw new UsageError("unknown option " + option);
            }
        }
        if (i >= argv.length) {
            throw new UsageError("missing main class");
        }
        if ((seed != null ? 1 : 0) + (explore != null ? 1 : 0) + (replay != null ? 1 : 0) > 1) {
            throw new UsageError("--seed, --explore and --replay: choose one");
        }
        if (runs != null && seed == null) {
            throw new UsageError("--seeds counts seeds: give the first with --seed");
        }
        if (maxRuns != null && explore == null) {
            throw new UsageError("--max-runs limits a search: give its bound with --explore");
        }
        if (spins != null && explore == null) {
            throw new UsageError("--spins shapes a search: give its bound with --explore");
        }
        Schedule schedule = null;
        if (replay != null) {
            String text;
            try {
                text = nz.rd.determino.internal.engine.ScheduleArgument.text(replay);
            } catch (java.io.IOException e) {
                throw new UsageError("--replay: can't read " + replay + ": " + e.getMessage());
            }
            try {
                schedule = Schedule.parse(text);
            } catch (RuntimeException e) {
                throw new UsageError("--replay: not a schedule (" + e.getMessage() + ")");
            }
        }
        ClassLoader loader = classpath.isEmpty()
                ? Cli.class.getClassLoader()
                : new URLClassLoader(classpath.toArray(URL[]::new), Cli.class.getClassLoader());
        try {
            Class<?> main;
            try {
                main = Class.forName(argv[i], false, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                throw new UsageError("no class " + argv[i] + " on the class path"
                        + (classpath.isEmpty() ? " (give the program's with -cp)" : ""));
            }
            try {
                Scenario.entryPoint(main, "main", 1);
            } catch (IllegalArgumentException e) {
                // No main(String[]) there (or two): the java launcher's "Main method not found", before anything runs.
                throw new UsageError(e.getMessage() + " (a main class has a static void main(String[]))");
            }
            Scenario s;
            try {
                // The loader, not main's own: a class determino's class path has too must still see -cp's classes.
                s = Scenario.main(loader, argv[i], Arrays.copyOfRange(argv, i + 1, argv.length));
            } catch (IllegalArgumentException e) {
                throw new UsageError(e.getMessage()); // A -Ddetermino.* property's value the scenario refuses.
            }
            if (memory != null) {
                s = s.memoryModel(memory);
            }
            if (edition != null) {
                s = s.edition(edition);
            } else if (!s.settings.editionChosen) {
                // The command line needs no choice: the latest, which every result line names and every schedule
                // records.
                s = s.edition(Edition.LATEST);
            }
            for (String[] o : options) {
                String name = o[1].substring(1);
                try {
                    s = o[1].startsWith("+")
                            ? Option.with(s, name)
                            : o[1].startsWith("=") ? Option.treat(s, name) : Option.without(s, name);
                } catch (IllegalArgumentException e) {
                    throw new UsageError(o[0] + ": " + e.getMessage());
                }
            }
            for (String loop : spinLoops) {
                s = s.spinLoop(loop);
            }
            for (String loop : workingLoops) {
                s = s.workingLoop(loop);
            }
            for (String loop : aggressive) {
                s = s.aggressiveSpins(loop);
            }
            try {
                s.check(); // An option the memory model refuses, before anything runs.
            } catch (IllegalArgumentException e) {
                throw new UsageError(e.getMessage());
            }
            try {
                return runs(s, explore, maxRuns, spins, schedule, seed, runs, out, err);
            } catch (RuntimeException | Error e) {
                throw new Ran(e);
            }
        } finally {
            // The jars stay open until the loader is closed: on Windows, files no one can delete until the JVM ends.
            if (loader instanceof URLClassLoader own) {
                try {
                    own.close();
                } catch (java.io.IOException e) {
                    // Closing is tidying up: the runs' results stand.
                }
            }
        }
    }

    /** The runs the command line asked for, set up by {@link #runChecked}: returns the exit status. */
    private static int runs(
            Scenario s,
            Integer explore,
            Integer maxRuns,
            Spins spins,
            Schedule schedule,
            Long seed,
            Integer runs,
            java.io.PrintStream out,
            java.io.PrintStream err) {
        if (explore != null) {
            Search search = s.search()
                    .bound(explore)
                    .reduction(Reduction.NEEDED_DEPARTURES)
                    .maxRuns(maxRuns == null ? Integer.MAX_VALUE : maxRuns);
            if (spins != null) {
                search.spins(spins);
            }
            SearchResult r = search.run();
            out.println(r.outcomes().size() + " outcome(s) in " + r.runs() + " run(s)"
                    + (r.complete() ? "" : " (stopped early)")
                    + (r.recovered() == 0
                            ? ""
                            : "; " + r.recovered() + " stalled and recovered by assuming spins (" + r.recoveryRuns()
                                    + " more runs; --with strictStalls to leave them stalled)")
                    + (r.spinsSkipped() == 0
                            ? ""
                            : "; " + r.spinsSkipped() + " departure(s) among repeated steps left out (--spins "
                                    + r.spins().name().toLowerCase(java.util.Locale.ROOT)
                                    + "; --spins every to try them all)")
                    + r.nearStepLimit().replace("steps a run may take", "steps a run may take (--step-limit)")
                    + "; options: " + s.describe());
            int status = OK;
            for (Map.Entry<String, Schedule> e : r.schedules().entrySet()) {
                Outcome o = r.outcomes().get(e.getKey());
                out.println(e.getKey());
                for (nz.rd.determino.run.Thrown t : o.uncaught()) {
                    out.println("    uncaught in thread \"" + t.thread() + "\": " + t);
                }
                if (o.stall() != null) {
                    out.println("    " + o.stall().replace("\n", "\n    "));
                }
                out.println("    replay: " + oneLine(e.getValue()));
                status = status == OK ? status(o) : status;
            }
            return status;
        }
        Outcome o = null;
        if (schedule != null) {
            String mismatch = s.optionsMismatch(schedule);
            if (mismatch != null) {
                err.println("--- warning: " + mismatch);
            }
            o = s.replay(schedule);
            o.output().forEach(out::println);
        } else {
            for (int k = 0; k < (runs == null ? 1 : runs); k++) {
                o = s.run(seed == null ? Oracle.usual() : Oracle.random(seed + k, 0.3));
                if (runs != null) {
                    err.println("--- seed " + (seed + k) + ": " + o.kind());
                }
                if (status(o) != OK) {
                    break;
                }
            }
            // With --seeds, the output of the run that stopped them, else of the last: the run the status is of.
            o.output().forEach(out::println);
        }
        if (!o.assumed().isEmpty()) {
            err.println("--- the run stalled, and finished assuming these loops are spins: "
                    + String.join(", ", o.assumed())
                    + " (--with strictStalls to leave it stalled; --spin-loop to make the assumption)");
        }
        int status = status(o);
        if (status == OK) {
            return status;
        }
        if (o.kind() != Outcome.Kind.FINISHED) {
            err.println("--- " + o.kind() + (o.detail() == null ? "" : ": " + o.detail()));
        }
        if (o.stall() != null) {
            err.println(o.stall());
        }
        if (o.thrown() != null) {
            o.thrown().printStackTrace(err);
        }
        for (nz.rd.determino.run.Thrown t : o.uncaught()) {
            err.println("--- uncaught in thread \"" + t.thread() + "\":");
            t.printStackTrace(err);
        }
        err.println("--- options: "
                + (o.schedule().options() != null ? o.schedule().options() : s.describe())); // A replay's own.
        err.println("--- replay: " + oneLine(o.schedule()));
        return status;
    }

    /** The exit status for a run that ended as {@code o}: see the class's documentation. */
    static int status(Outcome o) {
        return switch (o.kind()) {
            case FINISHED -> o.uncaught().isEmpty() ? OK : UNCAUGHT;
            case EXITED -> programStatus(o) != 0 ? EXITED : o.uncaught().isEmpty() ? OK : UNCAUGHT;
            case THREW -> THREW;
            case DEADLOCK -> DEADLOCK;
            case LOST_CONTROL -> LOST_CONTROL;
            case TIME_LIMIT -> TIME_LIMIT;
            case STEP_LIMIT -> STEP_LIMIT;
            case UNSUPPORTED -> UNSUPPORTED;
            case DIVERGED -> DIVERGED;
            case PRUNED -> PRUNED;
            case CONCURRENT_USE -> CONCURRENT_USE;
        };
    }

    private static String value(String[] argv, int i, String option) throws UsageError {
        if (i >= argv.length) {
            throw new UsageError(option + " needs a value");
        }
        return argv[i];
    }

    private static long number(String[] argv, int i, String option) throws UsageError {
        String v = value(argv, i, option);
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new UsageError(option + " takes a number, not " + v);
        }
    }

    /** A class path entry: a directory or a jar, as a URL. */
    private static URL url(String entry, String option) throws UsageError {
        try {
            return Path.of(entry).toUri().toURL();
        } catch (java.nio.file.InvalidPathException | java.net.MalformedURLException e) {
            throw new UsageError(option + ": " + e.getMessage());
        }
    }

    /**
     * {@code -cp dir/*}: every jar in the directory, by name, as the {@code java} launcher takes it (and a directory
     * that isn't there gives none, as it does).
     */
    private static List<URL> jars(String dir, String option) throws UsageError {
        Path d;
        try {
            d = Path.of(dir.isEmpty() ? "." : dir);
        } catch (java.nio.file.InvalidPathException e) {
            throw new UsageError(option + ": " + e.getMessage());
        }
        List<Path> jars;
        try (var list = java.nio.file.Files.list(d)) {
            jars = list.filter(p -> p.getFileName().toString().endsWith(".jar"))
                    .sorted()
                    .toList();
        } catch (java.io.IOException e) {
            return List.of();
        }
        List<URL> out = new ArrayList<>();
        for (Path jar : jars) {
            out.add(url(jar.toString(), option));
        }
        return out;
    }

    private static long positive(long n, String option) throws UsageError {
        if (n < 0 || n > Integer.MAX_VALUE) {
            throw new UsageError(option + " " + n + ": must be between 0 and " + Integer.MAX_VALUE);
        }
        return n;
    }

    /** A schedule's text form on one line, for a command line: what {@code --replay} takes. */
    static String oneLine(Schedule schedule) {
        return nz.rd.determino.internal.engine.ScheduleArgument.oneLine(
                schedule.text().strip());
    }

    /**
     * The status a program passed to {@code System.exit} ({@link Outcome#exitStatus}), as a process's parent sees it:
     * its low eight bits ({@code System.exit(256)} is 0). 1 if it didn't say.
     */
    private static int programStatus(Outcome o) {
        return o.exitStatus().orElse(1) & 0xFF;
    }

    private static final String USAGE =
            """
            usage: java -jar determino-core-VERSION-cli.jar [options] MainClass args...
              -cp PATH                 where the program's classes are (else determino's own class path): directories, jars,
                                       or dir/* for every jar in a directory
              --seed N [--seeds K]     a random schedule from seed N; with --seeds, seeds N to N+K-1, stopping at
                                       the first run whose exit status isn't 0 (else the usual schedule); a line on
                                       stderr names each seed, and the last run's output is printed
              --explore BOUND          every run within BOUND departures from the usual one, each outcome once
              --max-runs N             with --explore: stop the search after N runs
              --spins HOW              with --explore: where to depart among a thread's repeated steps (a loop
                                       waiting for another thread): fibonacci (the default), doubling, or every
              --replay SCHEDULE        the run a schedule describes: as printed, or a file holding it
              --memory-model MODEL     sequential, x86-64, arm64, jmm, arm32 or power (default: the edition's own model)
              --edition NAME           latest (the default: 2026-12-typical, what production JVMs commonly show, on
                                       x86-64), 2026-12-minimal (the model as specified, sequential) or
                                       2026-12-maximal (the most this edition models, on arm32)
              --with RULE              an option by name, on or with a value, for every class or a scope:
                                       --with hoistedReads, --with processors=4, --with 'hoistedReads(com.acme.**)=false'
                                       (Option; every name in its error); may be repeated
              --without NAME[(SCOPE)]  an on/off option off: --without spinHeuristic, --without 'loadBuffering(com.acme.**)'
              --step-limit N           a run ends STEP_LIMIT after N steps (default 1000000)
              --time-limit DURATION    a run ends TIME_LIMIT past this virtual time: 500ms, 2s, PT1M
              --treat SCOPE=PRESET     classes treated as a preset: UNDER_TEST, THREAD_SAFE, NOT_THREAD_SAFE or STATELESS;
                                       java.util.concurrent.*=UNDER_TEST brings JDK classes inside; may be repeated
              --spin-loop LOOP         a loop that only waits: pkg.Class#method[n] (its nth loop), pkg.Class#method:line,
                                       pkg.Class#method, pkg.Class#* or pkg.* (a STEP_LIMIT run names its loops);
                                       may be repeated
              --working-loop LOOP      a loop that does work, never a spin; may be repeated
              --aggressive-spins LOOPS loops there whose turns change nothing another thread has looked at stand
                                       aside; may be repeated
              -h, --help               this
            Exit status (with --seeds, the last run's; with --explore, the first outcome's that isn't 0):
              0   the run finished, or the program called System.exit(0), and no thread died of an uncaught exception
              1   the program called System.exit with another status (standard error gives it)
              2   usage error: nothing was run
              3   THREW: the main thread threw
              4   a thread other than main died of an uncaught exception (the run otherwise finished)
              5   DEADLOCK          6  LOST_CONTROL       7  TIME_LIMIT
              8   STEP_LIMIT        9  UNSUPPORTED       10  DIVERGED (a replay)       11  PRUNED
              12  CONCURRENT_USE    13  determino's own failure once runs had begun (the trace says what)""";

    private static int usage(java.io.PrintStream err, String problem) {
        err.println(problem);
        err.println(USAGE);
        return USAGE_ERROR;
    }
}
