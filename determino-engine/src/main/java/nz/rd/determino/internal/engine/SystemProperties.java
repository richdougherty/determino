package nz.rd.determino.internal.engine;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Every {@code -Ddetermino.*} system property, by name, and the one way they are read. The names are in three
 * namespaces:
 * <ul>
 *   <li>{@code determino.<name>}: public, listed in {@link #PUBLIC}. A setting for a whole build (CI).
 *   <li>{@code determino.debug.*}: diagnostics. They never change what a run does.
 *   <li>{@code determino.internal.*}: switches for determino's own tests and tools. Not a supported interface.
 * </ul>
 * A value is one of the words the property takes, in any case and with spaces around it ignored, and anything else is
 * refused with an error that names the property and the words it takes. So {@code -Ddetermino.internal.reuseClasses=yes}
 * is an error, not a quiet {@code false}. {@code SystemPropertiesTest} checks the namespaces, and that no other code
 * names a {@code determino.} property.
 */
public final class SystemProperties {
    private SystemProperties() {}

    // Public.

    /** The edition of every run that chooses none: {@code 2026-12-typical}, {@code latest}, or {@code required}. */
    public static final String EDITION = "determino.edition";
    /** The memory model of every run that chooses none: {@code arm64}. */
    public static final String MEMORY_MODEL = "determino.memoryModel";
    /** The platform every run simulates (experimental): {@code aix-ppc64-openj9}, as {@code Platform.named} takes. */
    public static final String PLATFORM = "determino.platform";
    /** Real I/O checks for every run: {@code off}, {@code default}, {@code report} or {@code strict}. */
    public static final String REAL_IO = "determino.realIo";
    /** Run on a JDK whose natives haven't been reviewed (not 21 or 25). */
    public static final String ANY_JDK = "determino.anyJdk";
    /** At least this many random seeds for every JUnit check. */
    public static final String SEEDS = "determino.seeds";
    /** The first seed of every JUnit check. */
    public static final String SEED = "determino.seed";
    /** A schedule to replay in place of every JUnit check's runs. */
    public static final String REPLAY = "determino.replay";
    /** {@code true}: say on standard error what determino is at ({@link Log}). So does {@code DETERMINO_LOG=true} in the environment. */
    public static final String LOG = "determino.log";

    /** The public names: every other name is under {@code determino.debug.} or {@code determino.internal.}. */
    public static final List<String> PUBLIC =
            List.of(EDITION, MEMORY_MODEL, PLATFORM, REAL_IO, ANY_JDK, SEEDS, SEED, REPLAY, LOG);

    // Diagnostics.

    /** Print the stack of anything a thread of the program under test threw. */
    public static final String DEBUG_STACK_TRACES = "determino.debug.stackTraces";
    /** Say how many JDK classes the host agent put real I/O checks into, and how long that took. */
    public static final String DEBUG_HOST_AGENT = "determino.debug.hostAgent";

    /** {@code determino.debug.dumpTransformed=<dir>}: the host agent writes each JDK class it rewrites there, for a transformation the JVM's verifier refuses. */
    public static final String DEBUG_DUMP_TRANSFORMED = "determino.debug.dumpTransformed";

    // Internal.

    /** {@code false}: a run defines its classes afresh instead of reusing an earlier run's. */
    public static final String INTERNAL_REUSE_CLASSES = "determino.internal.reuseClasses";
    /** {@code false}: each scenario rewrites its classes afresh instead of sharing a program made for an equal one. */
    public static final String INTERNAL_SHARE_PROGRAMS = "determino.internal.sharePrograms";
    /** {@code false}: a run starts new carrier threads instead of reusing an earlier run's. */
    public static final String INTERNAL_REUSE_CARRIERS = "determino.internal.reuseCarriers";
    /** The file the escape detector writes to; unset, the detector is off. */
    public static final String INTERNAL_ESCAPES = "determino.internal.escapes";
    /** How long, in ms, a thread under the race agent waits for its turn before the race is given up. */
    public static final String INTERNAL_RACE_PATIENCE = "determino.internal.racePatience";

    /**
     * How many worker threads a search makes its runs on unless it says ({@link nz.rd.determino.run.Search#threads}):
     * 1 if unset; 0, one per processor. For a build's own tests: a run mostly waits on the hand-off between host
     * threads, so runs made at once fill idle processors.
     */
    public static final String INTERNAL_SEARCH_THREADS = "determino.internal.searchThreads";

    /**
     * {@code -Ddetermino.internal.searchSpins=EVERY}: the default {@code Spins} of a search that doesn't
     * set one, to run a whole suite under a setting and compare what it finds.
     */
    public static final String INTERNAL_SEARCH_SPINS = "determino.internal.searchSpins";

    /**
     * What a search does about the runs that ones it has made show would be pruned: {@code on} (the default) leaves them
     * out, {@code off} makes and counts them, {@code checked} makes them, uncounted, and fails if one isn't pruned; it also
     * finishes every run that is pruned, and fails if one ends as no other does.
     */
    public static final String INTERNAL_SEARCH_FORESIGHT = "determino.internal.searchForesight";

    /** {@code java.util.logging}'s start is stepped through like other code, not one step ({@code Jul.start}): to compare the two. */
    public static final String INTERNAL_STEPPED_LOGGING_START = "determino.internal.steppedLoggingStart";

    /**
     * {@code true}: under ARM64, HotSpot's atomic instructions on a CPU that has them (ARMv8.1's LSE: Graviton2, Apple
     * M1, Raspberry Pi 5), not the exclusives it uses on others. They allow less: a volatile read-modify-write's store
     * comes before what follows it.
     */
    public static final String INTERNAL_ARM64_LSE = "determino.internal.arm64Lse";

    /**
     * For tests that show a broken model is noticed: rows of the hardware models' mapping to JVM instructions to leave without
     * their barriers, as {@code store.VOLATILE,fence.FULL,monitorExit}; {@code all} for every row.
     */
    public static final String INTERNAL_BROKEN_MAPPING = "determino.internal.brokenMapping";

    /** How many turns a thread spins for the baton before it parks (0: none), where the run's threads fit the processors. */
    public static final String INTERNAL_SPINS_BEFORE_PARK = "determino.internal.spinsBeforePark";

    /** How large a stack a run's thread has at the least, in bytes (2 MB). */
    public static final String INTERNAL_STACK_SIZE = "determino.internal.stackSize";

    /** {@code true}: on Linux, a run's threads and the one that waits for it share one processor (an experiment). */
    public static final String INTERNAL_PIN_RUNS = "determino.internal.pinRuns";

    /** {@code true}: a run's paths go as on a Windows host on one that isn't, for what can be tested of it there. */
    public static final String INTERNAL_WINDOWS_PATHS = "determino.internal.windowsPaths";

    /** {@link #LOG}, or else what the environment says: that reaches JVMs which a test or a build starts. */
    static boolean log() {
        return flag(LOG, "true".equalsIgnoreCase(System.getenv("DETERMINO_LOG")));
    }

    /**
     * The boolean property {@code name}: {@code otherwise} if it isn't set, else {@code true} or {@code false}.
     *
     * @throws IllegalArgumentException for any other value, an empty one included
     */
    public static boolean flag(String name, boolean otherwise) {
        return choice(name, otherwise ? "true" : "false", "true", "false").equals("true");
    }

    /**
     * The property {@code name}, as one of {@code words} (in the case given there): {@code otherwise} if it isn't set.
     *
     * @throws IllegalArgumentException for a value that isn't one of {@code words}
     */
    public static String choice(String name, String otherwise, String... words) {
        String value = System.getProperty(name);
        if (value == null) {
            return otherwise;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        for (String w : words) {
            if (w.toLowerCase(Locale.ROOT).equals(v)) {
                return w;
            }
        }
        throw new IllegalArgumentException("-D" + name + "=" + value + ": takes "
                + (words.length == 2
                        ? words[0] + " or " + words[1]
                        : "one of " + String.join(", ", Arrays.asList(words))));
    }

    /** The property {@code name} as given, trimmed; null if it isn't set or is blank. */
    public static String text(String name) {
        String value = System.getProperty(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * The whole-number property {@code name}: {@code otherwise} if it isn't set.
     *
     * @throws IllegalArgumentException for a value that isn't a whole number
     */
    public static long number(String name, long otherwise) {
        String value = System.getProperty(name);
        if (value == null) {
            return otherwise;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("-D" + name + "=" + value + ": takes a whole number");
        }
    }
}
