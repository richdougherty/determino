package nz.rd.determino;

import static nz.rd.determino.Option.BUSY_TIME;
import static nz.rd.determino.Option.COMPILER_REORDERINGS;
import static nz.rd.determino.Option.DEPENDENCY_ORDERING;
import static nz.rd.determino.Option.DIRECTORY_SYNC;
import static nz.rd.determino.Option.HOISTED_READS;
import static nz.rd.determino.Option.LOAD_BUFFERING;
import static nz.rd.determino.Option.LOAD_SCHEDULING;
import static nz.rd.determino.Option.LOCK_COARSENING;
import static nz.rd.determino.Option.LOCK_ELISION;
import static nz.rd.determino.Option.PRECISE_GC;
import static nz.rd.determino.Option.SHORT_LIVED_LOCALS;
import static nz.rd.determino.Option.SPURIOUS_CAS_FAILURES;
import static nz.rd.determino.Option.SPURIOUS_WAKEUPS;
import static nz.rd.determino.Option.STORE_SCHEDULING;
import static nz.rd.determino.Option.UNALIGNED_TEARING;
import static nz.rd.determino.Option.WORD_TEARING;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which behaviours a run may show beyond its memory model as specified: a dated set of defaults, set with
 * {@link Sandbox#edition(Edition)}. Each constant pins three things: the {@link Option}s that are on under each
 * {@link MemoryModel}, the model a sandbox runs under when none is given ({@link #defaultModel()}), and the depths
 * that change what a search can find ({@link #historyDepth()}, {@link #loopDepthLimit()},
 * {@link #loopCarriedLimit()}). A model or an option set by its own method always wins over the constant, whatever
 * the order of the calls; set on where the model refuses it, an option is still refused.
 *
 * <p>A dated constant never changes meaning: a later release adds new constants and leaves these as they are, so a
 * test that names one gives the same verdicts after an upgrade, and a schedule recorded under one replays under it.
 * {@link #LATEST} moves: it is the constant a release recommends. Each constant's table is written out in full
 * below (not computed from rules shared between constants), and a test pins it ({@code EditionConformanceTest}).
 *
 * <p>Nothing here changes what happens to a program from outside (faults, interrupts, the network, the disk's
 * writeback, the clock, a collection at random allocations): those are for a test to choose.
 */
public enum Edition {
    /**
     * The memory model exactly as it is specified, nothing added: under {@link MemoryModel#JMM} the letter, under
     * the CPU models the CPU as if the JIT kept program order. The cheapest searches and the fewest outcomes. Default
     * model {@link MemoryModel#SEQUENTIAL}.
     */
    E2026_12_MINIMAL(
            "2026-12-minimal",
            MemoryModel.SEQUENTIAL,
            32,
            4,
            256,
            Map.of(
                    MemoryModel.SEQUENTIAL, List.of(),
                    MemoryModel.X86_64, List.of(),
                    MemoryModel.ARM64, List.of(),
                    MemoryModel.JMM, List.of(),
                    MemoryModel.ARM32, List.of(),
                    MemoryModel.POWER, List.of())),

    /**
     * What production JVMs commonly show, at moderate cost: the JIT's reorderings as OpenJDK's HotSpot JIT makes them
     * ({@link Option#COMPILER_REORDERINGS} and its parts, with {@link Option#HOISTED_READS} under every model),
     * {@link Option#LOAD_BUFFERING} where the model has it, {@link Option#SPURIOUS_CAS_FAILURES} where the CPU has
     * them (not x86_64, whose {@code lock cmpxchg} never fails spuriously), {@link Option#SPURIOUS_WAKEUPS},
     * {@link Option#UNALIGNED_TEARING} and {@link Option#BUSY_TIME}. Under {@link MemoryModel#JMM}, dependency
     * ordering is on for the program's classes ({@link Option#DEPENDENCY_ORDERING}): every JVM gives it. Not
     * {@link Option#WORD_TEARING}: only a 32-bit JVM tears. Default model {@link MemoryModel#X86_64}.
     */
    E2026_12_TYPICAL(
            "2026-12-typical",
            MemoryModel.X86_64,
            32,
            4,
            256,
            Map.of(
                    MemoryModel.SEQUENTIAL,
                            List.of(
                                    HOISTED_READS,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    SPURIOUS_WAKEUPS,
                                    BUSY_TIME),
                    MemoryModel.X86_64,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    STORE_SCHEDULING,
                                    LOAD_SCHEDULING,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_WAKEUPS,
                                    BUSY_TIME),
                    MemoryModel.ARM64,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    LOAD_SCHEDULING,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    SPURIOUS_WAKEUPS,
                                    BUSY_TIME),
                    MemoryModel.JMM,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    DEPENDENCY_ORDERING,
                                    SPURIOUS_WAKEUPS,
                                    BUSY_TIME),
                    MemoryModel.ARM32,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    SPURIOUS_WAKEUPS,
                                    BUSY_TIME),
                    MemoryModel.POWER,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    SPURIOUS_WAKEUPS,
                                    BUSY_TIME))),

    /**
     * The most behaviours this edition models, whatever they cost: {@link #E2026_12_TYPICAL}'s, and
     * {@link Option#WORD_TEARING} where a JVM under the model may tear (not x86_64, AArch64 or POWER), the JDK's own classes
     * racing as on a JVM ({@link #jdkUnderTest}: java.util.concurrent, the collections and text classes that aren't
     * thread-safe, UNDER_TEST), {@link Option#DIRECTORY_SYNC}, and the run's own collector with a compiled
     * frame's dead locals ({@link Option#PRECISE_GC}, {@link Option#SHORT_LIVED_LOCALS}). It leaves out what happens
     * to a program from outside (faults, interrupts, the network, the disk's writeback, the clock, a collection at
     * random allocations ({@code gc(p)})), and the JMM letter's incoherent plain reads, which no JVM does. A later
     * edition's may model more. Default model {@link MemoryModel#ARM32}, the only CPU among them where word tearing is real.
     */
    E2026_12_MAXIMAL(
            "2026-12-maximal",
            MemoryModel.ARM32,
            32,
            4,
            256,
            Map.of(
                    MemoryModel.SEQUENTIAL,
                            List.of(
                                    HOISTED_READS,
                                    WORD_TEARING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    SPURIOUS_WAKEUPS,
                                    DIRECTORY_SYNC,
                                    PRECISE_GC,
                                    SHORT_LIVED_LOCALS,
                                    BUSY_TIME),
                    MemoryModel.X86_64,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    STORE_SCHEDULING,
                                    LOAD_SCHEDULING,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_WAKEUPS,
                                    DIRECTORY_SYNC,
                                    PRECISE_GC,
                                    SHORT_LIVED_LOCALS,
                                    BUSY_TIME),
                    MemoryModel.ARM64,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    LOAD_SCHEDULING,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    SPURIOUS_WAKEUPS,
                                    DIRECTORY_SYNC,
                                    PRECISE_GC,
                                    SHORT_LIVED_LOCALS,
                                    BUSY_TIME),
                    MemoryModel.JMM,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    WORD_TEARING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    DEPENDENCY_ORDERING,
                                    SPURIOUS_WAKEUPS,
                                    DIRECTORY_SYNC,
                                    PRECISE_GC,
                                    SHORT_LIVED_LOCALS,
                                    BUSY_TIME),
                    MemoryModel.ARM32,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    WORD_TEARING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    SPURIOUS_WAKEUPS,
                                    DIRECTORY_SYNC,
                                    PRECISE_GC,
                                    SHORT_LIVED_LOCALS,
                                    BUSY_TIME),
                    MemoryModel.POWER,
                            List.of(
                                    LOAD_BUFFERING,
                                    COMPILER_REORDERINGS,
                                    HOISTED_READS,
                                    LOCK_ELISION,
                                    LOCK_COARSENING,
                                    UNALIGNED_TEARING,
                                    SPURIOUS_CAS_FAILURES,
                                    SPURIOUS_WAKEUPS,
                                    DIRECTORY_SYNC,
                                    PRECISE_GC,
                                    SHORT_LIVED_LOCALS,
                                    BUSY_TIME)));

    /** The constant this release recommends: {@link #E2026_12_TYPICAL}. It moves from release to release; the dated ones don't. */
    public static final Edition LATEST = E2026_12_TYPICAL;

    /**
     * The JDK classes this edition brings inside, UNDER_TEST, under every model (as {@code treat(UNDER_TEST, ...)}
     * does): the synchronisers, futures and executors of java.util.concurrent, whose blocking and threads must be the
     * run's; and for {@link #E2026_12_MAXIMAL} all of java.util.concurrent with its locks and atomics (and JDBC's, which
     * takes executors), the collections that aren't thread-safe and the text classes.
     */
    public java.util.List<String> jdkUnderTest() {
        if (this != E2026_12_MAXIMAL) {
            return nz.rd.determino.internal.edition.E2026_12.SYNCHRONISERS;
        }
        java.util.List<String> all = new java.util.ArrayList<>(nz.rd.determino.internal.edition.E2026_12.CONCURRENCY);
        all.addAll(nz.rd.determino.internal.edition.E2026_12.RACY_COLLECTIONS);
        all.addAll(nz.rd.determino.internal.edition.E2026_12.RACY_TEXT);
        return java.util.List.copyOf(all);
    }

    /**
     * This edition's JDK table: what each JDK class is in a run, where that changes outcomes. Every 2026-12 edition has
     * the same one ({@code internal/edition/E2026_12}).
     */
    nz.rd.determino.internal.sandbox.JdkTable jdkTable() {
        return nz.rd.determino.internal.sandbox.JdkTable.E2026_12_TABLE;
    }

    /** The system property that sets the constant for a whole build: {@code -Ddetermino.edition=2026-12-typical} (or {@code latest}); {@code -Ddetermino.edition=required} chooses none but refuses a run that has none chosen. */
    public static final String PROPERTY = nz.rd.determino.internal.engine.SystemProperties.EDITION;

    private final String text;
    private final MemoryModel defaultModel;
    private final int historyDepth;
    private final int loopDepthLimit;
    private final int loopCarriedLimit;
    private final Map<MemoryModel, Set<Option<?>>> on;

    /** The value of {@link #PROPERTY} that makes a run with no edition chosen an error, not a warning: for CI. */
    static final String REQUIRED = "required";

    Edition(
            String text,
            MemoryModel defaultModel,
            int historyDepth,
            int loopDepthLimit,
            int loopCarriedLimit,
            Map<MemoryModel, List<Option<?>>> on) {
        this.text = text;
        this.defaultModel = defaultModel;
        this.historyDepth = historyDepth;
        this.loopDepthLimit = loopDepthLimit;
        this.loopCarriedLimit = loopCarriedLimit;
        EnumMap<MemoryModel, Set<Option<?>>> m = new EnumMap<>(MemoryModel.class);
        on.forEach((model, options) -> m.put(model, options.isEmpty() ? Set.of() : Option.inTableOrder(options)));
        if (m.size() != MemoryModel.values().length) {
            throw new AssertionError(text + " has no table for some model");
        }
        this.on = m;
    }

    /** The model a sandbox under this edition runs under when none is given. */
    public MemoryModel defaultModel() {
        return defaultModel;
    }

    /** {@link Sandbox#historyDepth} when not given. */
    public int historyDepth() {
        return historyDepth;
    }

    /** {@link Sandbox#loopDepthLimit} when not given. */
    public int loopDepthLimit() {
        return loopDepthLimit;
    }

    /** {@link Sandbox#loopCarriedLimit} when not given. */
    public int loopCarriedLimit() {
        return loopCarriedLimit;
    }

    /**
     * The options this constant has on under {@code model}, nothing set otherwise, in table order. A setting per
     * scope among them ({@link Option#DEPENDENCY_ORDERING}) is on for every class no scope names.
     */
    public Set<Option<?>> options(MemoryModel model) {
        return on.get(java.util.Objects.requireNonNull(model));
    }

    /** The constant as text, for a command line, a property, an annotation or a schedule: {@code 2026-12-typical}. */
    public String text() {
        return text;
    }

    /**
     * The constant {@code name} names: its {@link #text()} ({@code 2026-12-typical}), its enum name
     * ({@code E2026_12_TYPICAL}), or {@code latest} for {@link #LATEST}; any case. Every constant ever released stays
     * nameable, so that an old schedule replays.
     */
    public static Edition named(String name) {
        String n = name.trim();
        if (n.equalsIgnoreCase("latest")) {
            return LATEST;
        }
        for (Edition a : values()) {
            if (a.text.equalsIgnoreCase(n) || a.name().equalsIgnoreCase(n)) {
                return a;
            }
        }
        throw new IllegalArgumentException("no edition " + name + ": " + names());
    }

    /** "latest, 2026-12-minimal, ...": what {@link #named} takes, for messages. */
    static String names() {
        return "latest, "
                + String.join(
                        ", ",
                        java.util.Arrays.stream(values()).map(Edition::text).toList());
    }

    /** Whether the build is strict: {@code -Ddetermino.edition=required}. */
    static boolean required() {
        return REQUIRED.equalsIgnoreCase(nz.rd.determino.internal.engine.SystemProperties.text(PROPERTY));
    }

    /** The constant {@link #PROPERTY} names, or null if it isn't set (or is {@link #REQUIRED}). */
    static Edition fromProperty() {
        String p = nz.rd.determino.internal.engine.SystemProperties.text(PROPERTY);
        if (p == null || required()) {
            return null;
        }
        try {
            return named(p);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(PROPERTY + "=" + p + ": " + names());
        }
    }

    @Override
    public String toString() {
        return text;
    }
}
