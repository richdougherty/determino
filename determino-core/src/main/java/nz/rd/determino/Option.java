package nz.rd.determino;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.sandbox.MachineConfig;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.internal.sandbox.Rewriting;
import nz.rd.determino.internal.scope.Scoped;
import nz.rd.determino.internal.scope.ThreadNames;
import nz.rd.determino.internal.settings.Domain;
import nz.rd.determino.run.Oracle;

/**
 * Every option of a {@link Sandbox} that changes what a run may do or how far it goes, in one table: its name (the
 * {@code Sandbox} method that sets it), its {@link Kind}, when it is read ({@link Phase}), what it costs
 * ({@link Cost}), and the memory models that accept it. {@link Sandbox#describe()} is made from it, in its order, and
 * so are the refusals a run makes before it starts ("X() needs ..."), {@link Sandbox#with(Option, boolean)} and its
 * kin, and the front ends' options by name (JUnit's {@code with}/{@code without}, the CLI's
 * {@code --with}/{@code --without}, Lincheck's {@code withOptions}).
 *
 * <p>Each row is built by named steps: {@code widening("hoistedReads").partOfLayer().scopedByCode(...)}. A row
 * starts as an on/off switch for the whole run, off by default and read as a run is made ({@link Phase#RUN}); the
 * steps say what differs. A row that takes a value has a {@link Domain}, which reads its text.
 *
 * <p>An on/off switch ({@link #onOff()}) has {@code name(boolean)} and {@code name()} for {@code name(true)}. Unset,
 * {@link #SHUTDOWN_HOOKS} and {@link #SPIN_HEURISTIC} are on, a part of the compiler layer is on where the layer is,
 * and the rest are off, but for those the sandbox's {@link Edition} have on under its memory model. Set either
 * way, it is as set. The others take a value ({@code processors(4)}). By name, an on/off switch is {@code "name"}
 * (on), {@code "name=false"}; one with a value is {@code "name=value"} ({@link #with}).
 *
 * <p>Recording, notes, probes, snapshots, properties, environment variables and files aren't in it: they change
 * nothing a run does.
 *
 * <p>Not an enum, so that each row is typed by its value: {@code T} is {@link Boolean} for an on/off switch or a
 * setting per scope, else the value its {@link Domain} reads ({@code Option<Integer>} for {@link #PROCESSORS}). The
 * constants, {@link #values()} and {@link #name()} are as an enum's. {@link Sandbox#with(Option, Object)} is the typed
 * way to give one.
 *
 * @param <T> the value it takes
 */
public final class Option<T> {
    /** Every row, in table order: filled as the constants below are made. */
    private static final List<Option<?>> VALUES = new ArrayList<>();

    // How each class is treated ({@link Treatment}): read as classes are rewritten, by class, in this order, each
    // value checked against the ones before it. Set per scope ({@link Sandbox#treat}, or one option at a time with
    // {@link Sandbox#with(Option, String, Object)}), or for the run.
    /** {@link Treatment.State}: each run's own copy of a class, or the host's. */
    public static final Option<Treatment.State> STATE =
            new Option<>("STATE", treatment("state", Domain.of(Treatment.State.class)));
    /** {@link Treatment.Steps}: where threads may switch in a class's code. Needs {@code state=PER_RUN}, but for NONE. */
    public static final Option<Treatment.Steps> STEPS =
            new Option<>("STEPS", treatment("steps", Domain.of(Treatment.Steps.class)));
    /** {@link Treatment.Ordering}: what orders a call into a class. AS_CODED exactly where {@code steps=INSIDE}. */
    public static final Option<Treatment.Ordering> ORDERING =
            new Option<>("ORDERING", treatment("ordering", Domain.of(Treatment.Ordering.class)));
    /** {@link Treatment.ConcurrentUse}: REPORTED only where {@code steps=AT_CALLS} and {@code ordering=NONE}. */
    public static final Option<Treatment.ConcurrentUse> CONCURRENT_USE =
            new Option<>("CONCURRENT_USE", treatment("concurrentUse", Domain.of(Treatment.ConcurrentUse.class)));

    // The memory model.
    /**
     * {@link Sandbox#memoryModel}: for the run, the machine's model (read as a run is made, so rewritten classes are
     * shared across models; kept as {@code Rules.model}); per scope, matched against the class that declares the field,
     * the model of that class's fields (read as classes are rewritten). A scope may only make fields stronger, as the
     * machine runs one model: its value is {@link MemoryModel#SEQUENTIAL}, or the run's model (which undoes a wider
     * scope), and it needs {@code steps=INSIDE}. Fewer runs where SEQUENTIAL: its fields have no departures.
     */
    public static final Option<MemoryModel> MEMORY_MODEL = new Option<>(
            "MEMORY_MODEL",
            narrowing("memoryModel")
                    .costs(Cost.CHEAP)
                    .keptWithProgram()
                    .matched(Matched.DECLARING_CLASS)
                    .takesValue(
                            Domain.of("a memory model", MemoryModel::named, MemoryModel::name),
                            (sb, v) -> sb.memoryModel(v),
                            (p, s) -> modelScopes(s)));

    // The memory model's options.
    /** {@link Sandbox#loadBuffering}. Runs: LB under ARM64 at bound 2, 322 off, 638 on. */
    public static final Option<Boolean> LOAD_BUFFERING = new Option<>(
            "LOAD_BUFFERING",
            widening("loadBuffering")
                    .costs(Cost.DOUBLES_RUNS)
                    .scopedByCode()
                    .onlyUnder(
                            s -> weakEnoughToReorderLoads(s),
                            s ->
                                    "loadBuffering() needs a memory model that allows it (JMM, ARM64, ARM32, POWER, or X86_64 with"
                                            + " compilerReorderings()), not " + s.memoryModel + withoutLayer(s)));
    /** {@link Sandbox#incoherentPlainReads}. */
    public static final Option<Boolean> INCOHERENT_PLAIN_READS = new Option<>(
            "INCOHERENT_PLAIN_READS",
            widening("incoherentPlainReads")
                    .onlyUnder(
                            Option::jmm,
                            s -> "incoherentPlainReads() needs the Java memory model (JMM), not " + s.memoryModel));
    /**
     * {@link Sandbox#pendingLoads}: kept with the program, whose classes it rewrites (a load split into its issue and its
     * read at the value's first use). A prototype, off in every edition: {@link Sandbox#pendingLoads} says what it
     * covers.
     */
    public static final Option<Boolean> PENDING_LOADS = new Option<>(
            "PENDING_LOADS",
            widening("pendingLoads")
                    .rewritesPerScope()
                    .onlyUnder(
                            s -> weakEnoughToReorderLoads(s),
                            s ->
                                    "pendingLoads() needs a memory model that lets a load be made after a later store (JMM, ARM64,"
                                            + " ARM32, POWER, or X86_64 with compilerReorderings()), not "
                                            + s.memoryModel
                                            + withoutLayer(s)));
    /** {@link Sandbox#compilerReorderings}: the JIT compiler's layer, whose parts are the five that follow. */
    public static final Option<Boolean> COMPILER_REORDERINGS = new Option<>(
            "COMPILER_REORDERINGS",
            widening("compilerReorderings")
                    .scopedByCode()
                    .onlyUnder(
                            s -> s.memoryModel != MemoryModel.SEQUENTIAL,
                            s ->
                                    "compilerReorderings() needs a memory model with stores to reorder (X86_64, ARM64, ARM32 or"
                                            + " JMM), not SEQUENTIAL: use hoistedReads() for compiled loops under SEQUENTIAL"));
    /** {@link Sandbox#hoistedReads}: a part of the compiler layer, and on its own under any model. */
    public static final Option<Boolean> HOISTED_READS =
            new Option<>("HOISTED_READS", widening("hoistedReads").partOfLayer().scopedByCode());
    /** {@link Sandbox#storeScheduling}: a part of the compiler layer, under X86_64; requires it. */
    public static final Option<Boolean> STORE_SCHEDULING = new Option<>(
            "STORE_SCHEDULING",
            widening("storeScheduling")
                    .partOfLayer()
                    .requiresLayer()
                    .scopedByCode()
                    .onlyUnder(
                            s -> s.memoryModel == MemoryModel.X86_64,
                            s ->
                                    "storeScheduling() is the compiler's order of the stores x86_64 buffers (X86_64); under "
                                            + s.memoryModel + " the model reorders stores already"));
    /** {@link Sandbox#loadScheduling}: a part of the compiler layer, under X86_64 and ARM64; requires it. */
    public static final Option<Boolean> LOAD_SCHEDULING = new Option<>(
            "LOAD_SCHEDULING",
            widening("loadScheduling")
                    .partOfLayer()
                    .requiresLayer()
                    .scopedByCode()
                    .onlyUnder(
                            s -> s.memoryModel == MemoryModel.X86_64 || s.memoryModel == MemoryModel.ARM64,
                            s -> "loadScheduling() is the compiler's order of loads under X86_64 or ARM64; under "
                                    + s.memoryModel + " the model reorders loads already"));
    /** {@link Sandbox#lockElision}: a part of the compiler layer; requires it. */
    public static final Option<Boolean> LOCK_ELISION = new Option<>(
            "LOCK_ELISION",
            widening("lockElision").partOfLayer().requiresLayer().scopedByCode());
    /** {@link Sandbox#lockCoarsening}: a part of the compiler layer; requires it. */
    public static final Option<Boolean> LOCK_COARSENING = new Option<>(
            "LOCK_COARSENING",
            widening("lockCoarsening").partOfLayer().requiresLayer().scopedByCode());
    /** {@link Sandbox#wordTearing}. */
    public static final Option<Boolean> WORD_TEARING = new Option<>(
            "WORD_TEARING",
            widening("wordTearing")
                    .onlyUnder(
                            s -> s.memoryModel != MemoryModel.X86_64
                                    && s.memoryModel != MemoryModel.ARM64
                                    && s.memoryModel != MemoryModel.POWER,
                            s -> "wordTearing() is a 32-bit JVM's, and " + s.memoryModel
                                    + " models a 64-bit CPU, where no JVM tears: use ARM32 (OpenJDK's 32-bit ARM port),"
                                    + " SEQUENTIAL or JMM"));
    /** {@link Sandbox#unalignedTearing}. */
    public static final Option<Boolean> UNALIGNED_TEARING =
            new Option<>("UNALIGNED_TEARING", widening("unalignedTearing"));
    /** {@link Sandbox#bulkCopyOrder}: experimental. */
    public static final Option<Boolean> BULK_COPY_ORDER = new Option<>("BULK_COPY_ORDER", widening("bulkCopyOrder"));
    /** {@link Sandbox#spuriousCasFailures}. */
    public static final Option<Boolean> SPURIOUS_CAS_FAILURES = new Option<>(
            "SPURIOUS_CAS_FAILURES", widening("spuriousCasFailures").scopedByCode());
    /**
     * {@link Sandbox#historyDepth}: how far back a stale read or a 2+2W write may go, 32 by default. A fidelity setting:
     * shallower leaves outcomes out, so it widens as it grows.
     */
    public static final Option<Integer> HISTORY_DEPTH = new Option<>(
            "HISTORY_DEPTH",
            widening("historyDepth")
                    .takesValue(
                            Domain.INT,
                            Sandbox::historyDepth,
                            (p, s) -> s.historyDepth() == s.edition.historyDepth()
                                    ? null
                                    : String.valueOf(s.historyDepth())));

    // Settings per scope.
    /** {@link Sandbox#dependencyOrdering}. */
    public static final Option<Boolean> DEPENDENCY_ORDERING = new Option<>(
            "DEPENDENCY_ORDERING",
            narrowing("dependencyOrdering")
                    .costs(Cost.CHEAP)
                    .perScope(Matched.OBJECT_CLASS, (p, s) -> s.dependencyOrdering())
                    .onlyUnder(
                            Option::jmm,
                            s -> "dependencyOrdering() needs the Java memory model (JMM), not " + s.memoryModel
                                    + ", which orders dependencies anyway"));
    /** {@link Sandbox#unsteppedArrays}. Fewer steps and runs. Scoped, it needs {@code steps=INSIDE}. */
    public static final Option<Boolean> UNSTEPPED_ARRAYS = new Option<>(
            "UNSTEPPED_ARRAYS", narrowing("unsteppedArrays").costs(Cost.CHEAP).rewritesPerScope());

    // The JDK.
    /** {@link Sandbox#strictJdk}: off, an unreviewed JDK call is taken for a full fence. */
    public static final Option<Boolean> STRICT_JDK =
            new Option<>("STRICT_JDK", narrowing("strictJdk").costs(Cost.CHEAP));
    /** {@link Sandbox#realIo}: {@code OFF}, {@code DEFAULT}, {@code REPORT} or {@code STRICT}. Safety, not modelling. */
    public static final Option<RealIo> REAL_IO = new Option<>(
            "REAL_IO",
            environment("realIo").costs(Cost.CHEAP).takesValue(Values.REAL_IO, Sandbox::realIo, Option::realIoSaid));

    // The machine.
    /** {@link Sandbox#processors}. */
    public static final Option<Integer> PROCESSORS = new Option<>(
            "PROCESSORS",
            environment("processors")
                    .takesValue(
                            Domain.INT,
                            Sandbox::processors,
                            (p, s) -> s.processors == MachineConfig.PROCESSORS ? null : String.valueOf(s.processors)));
    /** {@link Sandbox#virtualThreads}: {@code carriers,jdk}. */
    public static final Option<List<Integer>> VIRTUAL_THREADS = new Option<>(
            "VIRTUAL_THREADS",
            environment("virtualThreads")
                    .takesValue(
                            Domain.list(Domain.INT, 2),
                            (sb, a) -> sb.virtualThreads(a.get(0), a.get(1)),
                            (p, s) -> s.carriers == 0 && s.virtualThreadJdk == 21
                                    ? null
                                    : s.carriers + "," + s.virtualThreadJdk));
    /** {@link Sandbox#timeZone}. Not a choice. */
    public static final Option<ZoneId> TIME_ZONE = new Option<>(
            "TIME_ZONE",
            environment("timeZone")
                    .costs(Cost.CHEAP)
                    .takesValue(
                            Domain.ZONE,
                            Sandbox::timeZone,
                            (p, s) -> s.timeZone.equals(ZoneId.of("UTC")) ? null : s.timeZone.toString()));
    /** {@link Sandbox#locale}: a language tag. Not a choice. */
    public static final Option<Locale> LOCALE = new Option<>(
            "LOCALE",
            environment("locale")
                    .costs(Cost.CHEAP)
                    .takesValue(
                            Domain.LOCALE,
                            Sandbox::locale,
                            (p, s) -> s.locale.equals(Locale.US) ? null : s.locale.toLanguageTag()));
    /** {@link Sandbox#platform}: a preset's name ({@link Platform#named}). A platform of a test's own has no text to read back. */
    public static final Option<Platform> PLATFORM = new Option<>(
            "PLATFORM",
            environment("platform")
                    .takesValue(
                            Domain.of("a platform", Platform::named, Platform::name),
                            Sandbox::platform,
                            (p, s) -> s.platform == null ? null : s.platform.name()));
    /** {@link Sandbox#identityHashBits}. Not a choice: which objects collide follows {@link #HASH_SALT}. */
    public static final Option<Integer> IDENTITY_HASH_BITS = new Option<>(
            "IDENTITY_HASH_BITS",
            environment("identityHashBits")
                    .costs(Cost.CHEAP)
                    .takesValue(
                            Domain.INT,
                            Sandbox::identityHashBits,
                            (p, s) -> s.identityHashBits == 0 ? null : String.valueOf(s.identityHashBits)));
    /** {@link Sandbox#shutdownHooks}: on unless turned off. */
    public static final Option<Boolean> SHUTDOWN_HOOKS =
            new Option<>("SHUTDOWN_HOOKS", environment("shutdownHooks").onByDefault());

    // What may happen to a run from outside.
    /** {@link Sandbox#interrupts}: on or off, or by name {@code interrupts=GLOB} for the threads a glob names. */
    public static final Option<Boolean> INTERRUPTS =
            new Option<>("INTERRUPTS", widening("interrupts").matched(Matched.THREAD));
    /** {@link Sandbox#spuriousWakeups}. */
    public static final Option<Boolean> SPURIOUS_WAKEUPS =
            new Option<>("SPURIOUS_WAKEUPS", widening("spuriousWakeups"));
    /** {@link Sandbox#hashSalt}. Not a choice: one order of many. */
    public static final Option<Long> HASH_SALT = new Option<>(
            "HASH_SALT",
            environment("hashSalt")
                    .costs(Cost.CHEAP)
                    .takesValue(
                            Domain.LONG,
                            Sandbox::hashSalt,
                            (p, s) -> s.machine.hashSalt() == 0 ? null : String.valueOf(s.machine.hashSalt())));
    /**
     * {@link Sandbox#faults}: {@code probability,KIND,...} on every thread, or {@code probability,THREADS,KIND,...} on
     * the threads a glob names ({@code 0.01,!main,OUT_OF_MEMORY}; a glob with a comma of its own can't be given so).
     */
    public static final Option<String> FAULTS = new Option<>(
            "FAULTS",
            widening("faults").matched(Matched.THREAD).takesValue(Domain.TEXT, Option::faults, Option::faults));
    /** {@link Sandbox#faultPoint}. */
    public static final Option<String> FAULT_POINT = new Option<>(
            "FAULT_POINT",
            environment("faultPoint")
                    .keptWithProgram()
                    .matched(Matched.METHOD)
                    .takesValue(
                            Domain.TEXT,
                            Sandbox::faultPoint,
                            (p, s) -> p.rewriting.faultPoints().isEmpty()
                                    ? null
                                    : String.join(",", new TreeSet<>(p.rewriting.faultPoints()))));
    /** {@link Sandbox#networkCapacity}: bytes. */
    public static final Option<Integer> NETWORK_CAPACITY = new Option<>(
            "NETWORK_CAPACITY",
            widening("networkCapacity")
                    .takesValue(
                            Domain.INT,
                            Sandbox::networkCapacity,
                            (p, s) -> s.machine.netCapacity() > 0 ? String.valueOf(s.machine.netCapacity()) : null));
    /** {@link Sandbox#networkLatency}: {@code min,max} ({@code 1ms,5ms}). */
    public static final Option<List<Duration>> NETWORK_LATENCY = new Option<>(
            "NETWORK_LATENCY",
            widening("networkLatency")
                    .takesValue(
                            Domain.list(Domain.DURATION, 2),
                            (sb, a) -> sb.networkLatency(a.get(0), a.get(1)),
                            (p, s) -> s.machine.latencyMax() > 0
                                    ? s.machine.latencyMin() + "ms," + s.machine.latencyMax() + "ms"
                                    : null));
    /** {@link Sandbox#datagrams}: {@code loss,duplication}. */
    public static final Option<List<Double>> DATAGRAMS = new Option<>(
            "DATAGRAMS",
            widening("datagrams")
                    .takesValue(
                            Domain.list(Domain.DOUBLE, 2),
                            (sb, a) -> sb.datagrams(a.get(0), a.get(1)),
                            (p, s) -> s.machine.datagramLoss() > 0 || s.machine.datagramDuplication() > 0
                                    ? s.machine.datagramLoss() + "," + s.machine.datagramDuplication()
                                    : null));
    /** {@link Sandbox#networkResets}: a probability. */
    public static final Option<Double> NETWORK_RESETS = new Option<>(
            "NETWORK_RESETS",
            widening("networkResets")
                    .takesValue(
                            Domain.DOUBLE,
                            Sandbox::networkResets,
                            (p, s) -> s.machine.netResets() > 0 ? String.valueOf(s.machine.netResets()) : null));
    /** {@link Cluster#networkPartitions}: {@code probability,duration,...}; a cluster's only. */
    public static final Option<String> NETWORK_PARTITIONS = new Option<>(
            "NETWORK_PARTITIONS",
            widening("networkPartitions")
                    .takesValue(Domain.TEXT, Option::networkPartitions, Option::networkPartitions));
    /** {@link Sandbox#networkInterfaces}: an {@link NetworkInterfaces} preset. */
    public static final Option<NetworkInterfaces> NETWORK_INTERFACES = new Option<>(
            "NETWORK_INTERFACES",
            environment("networkInterfaces")
                    .takesValue(
                            Domain.of(NetworkInterfaces.class),
                            Sandbox::networkInterfaces,
                            (p, s) -> s.machine.interfaces() != NetworkInterfaces.TYPICAL
                                    ? s.machine.interfaces().toString()
                                    : null));
    /** {@link Sandbox#diskWriteback}: a delay ({@code 100ms}). */
    public static final Option<Duration> DISK_WRITEBACK = new Option<>(
            "DISK_WRITEBACK",
            widening("diskWriteback")
                    .takesValue(
                            Domain.DURATION,
                            Sandbox::diskWriteback,
                            (p, s) -> s.writebackMillis != Long.MAX_VALUE ? s.writebackMillis + "ms" : null));
    /** {@link Sandbox#directorySync}. */
    public static final Option<Boolean> DIRECTORY_SYNC = new Option<>("DIRECTORY_SYNC", widening("directorySync"));

    // The collector.
    /** {@link Sandbox#gc}: a probability. */
    public static final Option<Double> GC = new Option<>(
            "GC",
            widening("gc")
                    .takesValue(
                            Domain.DOUBLE,
                            Sandbox::gc,
                            (p, s) -> s.machine.gc() >= 0 ? String.valueOf(s.machine.gc()) : null));
    /** {@link Sandbox#preciseGc}: "slow" (its javadoc, README): every frame, local store, call and allocation instrumented. */
    public static final Option<Boolean> PRECISE_GC = new Option<>(
            "PRECISE_GC",
            widening("preciseGc")
                    .costs(Cost.SLOW_INSTRUMENTED)
                    .implies(GC, 0.0)
                    .keptWithProgram((p, s) -> p.rewriting.collected()));
    /** {@link Sandbox#shortLivedLocals}: under {@link #PRECISE_GC}, which it turns on. */
    public static final Option<Boolean> SHORT_LIVED_LOCALS = new Option<>(
            "SHORT_LIVED_LOCALS",
            widening("shortLivedLocals")
                    .costs(Cost.SLOW_INSTRUMENTED)
                    .implies(PRECISE_GC, true)
                    .keptWithProgram((p, s) -> p.rewriting.lastUse()));
    /** {@link Sandbox#heapSize}: bytes; under {@link #PRECISE_GC}, which it turns on. */
    public static final Option<Long> HEAP_SIZE = new Option<>(
            "HEAP_SIZE",
            widening("heapSize")
                    .costs(Cost.SLOW_INSTRUMENTED)
                    .implies(PRECISE_GC, true)
                    .takesValue(
                            Domain.LONG,
                            Sandbox::heapSize,
                            (p, s) -> s.machine.heap() > 0 ? String.valueOf(s.machine.heap()) : null));

    // Steps, time, loops and stalls.
    /** {@link Sandbox#stepLimit}. */
    public static final Option<Long> STEP_LIMIT = new Option<>(
            "STEP_LIMIT",
            limit("stepLimit")
                    .takesValue(
                            Domain.LONG,
                            Sandbox::stepLimit,
                            (p, s) -> s.stepLimit > 0 && s.stepLimit != new Config(Oracle.usual()).stepLimit()
                                    ? String.valueOf(s.stepLimit)
                                    : null));
    /** {@link Sandbox#timeLimit}: a duration ({@code 500ms}, {@code 2s}, {@code PT1S}). */
    public static final Option<Duration> TIME_LIMIT = new Option<>(
            "TIME_LIMIT",
            limit("timeLimit")
                    .takesValue(
                            Domain.DURATION,
                            Sandbox::timeLimit,
                            (p, s) -> s.timeLimit != Engine.NEVER
                                    ? Duration.ofNanos(s.timeLimit).toString()
                                    : null));
    /** {@link Sandbox#busyTime}. */
    public static final Option<Boolean> BUSY_TIME = new Option<>("BUSY_TIME", widening("busyTime"));
    /** {@link Sandbox#spinWaits}: {@code pkg.Class#method}; each given adds one. */
    public static final Option<String> SPIN_WAITS = new Option<>(
            "SPIN_WAITS",
            narrowing("spinWaits")
                    .matched(Matched.METHOD)
                    .takesValue(
                            Domain.TEXT,
                            (sb, v) -> sb.spinWaits(Domain.list(v).toArray(String[]::new)),
                            (p, s) -> s.waitingIn.isEmpty() ? null : String.join(",", s.waitingIn)));
    /**
     * {@link Sandbox#spinHeuristic}: on unless turned off. Detection cuts usual-run steps by about 4x and search runs by
     * about 2x, measured over a corpus of loop shapes.
     */
    public static final Option<Boolean> SPIN_HEURISTIC = new Option<>(
            "SPIN_HEURISTIC", narrowing("spinHeuristic").costs(Cost.CHEAP).onByDefault());
    /** {@link Sandbox#spinLoop}: one rule; each given adds one. */
    public static final Option<String> SPIN_LOOP = new Option<>(
            "SPIN_LOOP",
            narrowing("spinLoop")
                    .matched(Matched.LOOP)
                    .takesValue(Domain.TEXT, Sandbox::spinLoop, (p, s) -> rules(s.loopRules.spins())));
    /** {@link Sandbox#workingLoop}: one rule; each given adds one. */
    public static final Option<String> WORKING_LOOP = new Option<>(
            "WORKING_LOOP",
            widening("workingLoop")
                    .matched(Matched.LOOP)
                    .takesValue(Domain.TEXT, Sandbox::workingLoop, (p, s) -> rules(s.loopRules.working())));
    /** {@link Sandbox#aggressiveSpins}: one rule; each given adds one. */
    public static final Option<String> AGGRESSIVE_SPINS = new Option<>(
            "AGGRESSIVE_SPINS",
            narrowing("aggressiveSpins")
                    .matched(Matched.LOOP)
                    .takesValue(Domain.TEXT, Sandbox::aggressiveSpins, (p, s) -> rules(s.loopRules.aggressive())));
    /** {@link Sandbox#loopDepthLimit}: how many loops deep spin detection follows, 4 by default. */
    public static final Option<Integer> LOOP_DEPTH_LIMIT = new Option<>(
            "LOOP_DEPTH_LIMIT",
            limit("loopDepthLimit")
                    .takesValue(
                            Domain.INT,
                            Sandbox::loopDepthLimit,
                            (p, s) -> s.loops().depth() == s.edition.loopDepthLimit()
                                    ? null
                                    : String.valueOf(s.loops().depth())));
    /** {@link Sandbox#loopCarriedLimit}: how many values a loop's turn carries that spin detection compares, 256 by default. */
    public static final Option<Integer> LOOP_CARRIED_LIMIT = new Option<>(
            "LOOP_CARRIED_LIMIT",
            limit("loopCarriedLimit")
                    .takesValue(
                            Domain.INT,
                            Sandbox::loopCarriedLimit,
                            (p, s) -> s.loops().carried() == s.edition.loopCarriedLimit()
                                    ? null
                                    : String.valueOf(s.loops().carried())));
    /**
     * {@link Sandbox#strictStalls}: off, stall recovery assumes spins (a narrowing heuristic), at 77 more runs over a
     * corpus of loop shapes (2.5%); on saves them.
     */
    public static final Option<Boolean> STRICT_STALLS =
            new Option<>("STRICT_STALLS", narrowing("strictStalls").costs(Cost.CHEAP));

    /** What an option does to the behaviours a run may show. */
    public enum Kind {
        /** Adds behaviours a real JVM may show: off, a search may miss a bug. */
        WIDENING,
        /** A heuristic that leaves behaviours out, or an option that fails rather than assume one: a soundness trade. */
        NARROWING,
        /** A parameter of the machine the program sees, with no direction. */
        ENVIRONMENT,
        /** How far a run or search goes. */
        LIMIT
    }

    /** When a setting is read: as the program's classes are rewritten, or as a run is made. */
    public enum Phase {
        /**
         * As the program's classes are rewritten: it is part of the program's key, so a scenario differing only in it
         * doesn't share the rewritten classes.
         */
        REWRITE,
        /** As a run is made: scenarios differing only in it share the rewritten classes. */
        RUN
    }

    /** What an option costs when on, from measurements or documentation; {@link #UNKNOWN} where there are none. */
    public enum Cost {
        /** Little or nothing: no new choices, or fewer runs. */
        CHEAP,
        /** About twice the runs of a search. */
        DOUBLES_RUNS,
        /** Slower runs: more of the program instrumented. */
        SLOW_INSTRUMENTED,
        /** More than that. */
        EXPENSIVE,
        /** Not measured. */
        UNKNOWN
    }

    /**
     * What a scope given to a setting is matched against: the class a scope must name for the setting to apply at an
     * access, or {@link #RUN} for a setting that takes no scope. Each setting has the one its meaning needs: whether a
     * field is volatile is a property of the field, so of the class that declares it; dependency ordering, of the
     * object read through; how code is run, of the code.
     */
    public enum Matched {
        /** Nothing: the setting is for the whole run, and takes no scope. */
        RUN,
        /** The class of the code that does the access (or that holds the loop, the method). */
        CODE,
        /** The class that declares the field accessed. */
        DECLARING_CLASS,
        /** The class of the object read through (an array by its element class). */
        OBJECT_CLASS,
        /** A loop: its class, method and place in the method ({@code pkg.Class#method[n]}, {@code :line}). */
        LOOP,
        /** A method, by its class and name ({@code pkg.Class#method}, {@code pkg.Class#*}). */
        METHOD,
        /** A thread, by its name (a glob: {@code "actor-*"}, {@code "!main"}). */
        THREAD,
        /** A class, by binary name: the class and its nested classes, or a package ({@code pkg.*}). */
        CLASS;

        /** For people: "the class of the code that does the access". */
        public String described() {
            return switch (this) {
                case RUN -> "nothing: it is for the whole run";
                case CODE -> "the class of the code that does the access";
                case DECLARING_CLASS -> "the class that declares the field";
                case OBJECT_CLASS -> "the class of the object read through";
                case LOOP -> "the loop, by its class, method and place in the method";
                case METHOD -> "the method, by its class and name";
                case THREAD -> "the thread's name";
                case CLASS -> "the class, with its nested classes";
            };
        }
    }

    // A row of the table, built by named steps.

    /** {@code (program, settings)}: an on/off switch's value when unset (settings) or as the program has it (program). */
    @FunctionalInterface
    interface State {
        boolean of(Program p, Settings s);
    }

    /** {@code (program, settings)}: a setting per scope, as given. */
    @FunctionalInterface
    interface ScopedOf {
        Scoped<Boolean> of(Program p, Settings s);
    }

    /** Sets an option that takes a value, from its value ({@code 4}, {@code [1ms, 5ms]}). */
    @FunctionalInterface
    interface Setter<T> {
        Sandbox<?> set(Sandbox<?> sandbox, T value);
    }

    /** A value's text in {@link Sandbox#describe()}, or null where it is as by default. */
    @FunctionalInterface
    interface Said {
        String of(Program p, Settings s);
    }

    /**
     * One row of the table, built by named steps from {@link #widening}, {@link #narrowing}, {@link #environment} or
     * {@link #limit}: an on/off switch for the whole run that is off by default and read as a run is made, unless a
     * step says otherwise.
     */
    static final class Row {
        private final String name;
        private final Kind kind;
        private Phase phase = Phase.RUN;
        private Cost cost = Cost.UNKNOWN;
        private State state = (p, s) -> false;
        private Predicate<Settings> accepts;
        private Function<Settings, String> refusal;
        private Domain<?> domain;
        private Setter<Object> setter;
        private boolean treatment;
        private Said said;
        private Matched matched = Matched.RUN;
        private boolean perScope;
        private Option<?> option;
        private ScopedOf scoped;
        private boolean partOfLayer;
        private boolean requiresLayer;
        private final java.util.Map<Option<?>, Object> implies = new java.util.LinkedHashMap<>();

        private Row(String name, Kind kind) {
            this.name = name;
            this.kind = kind;
        }

        /** What it costs when on. */
        Row costs(Cost cost) {
            this.cost = cost;
            return this;
        }

        /** On unless turned off. */
        Row onByDefault() {
            this.state = (p, s) -> true;
            return this;
        }

        /** Accepted only where {@code accepts} holds; elsewhere refused on, with {@code refusal}'s message. */
        Row onlyUnder(Predicate<Settings> accepts, Function<Settings, String> refusal) {
            this.accepts = accepts;
            this.refusal = refusal;
            return this;
        }

        /** Read as the program's classes are rewritten: {@code state} says whether the program has it on. */
        Row keptWithProgram(State state) {
            this.phase = Phase.REWRITE;
            this.state = state;
            return this;
        }

        /** Read as the program's classes are rewritten. */
        Row keptWithProgram() {
            this.phase = Phase.REWRITE;
            return this;
        }

        /**
         * On (or given a value), it gives {@code option} {@code value} wherever nothing sets that option: preciseGc
         * gives {@code gc(0)}. Set off by hand, {@code option} takes this off too.
         */
        Row implies(Option<?> option, Object value) {
            this.implies.put(option, value);
            return this;
        }

        /** A scope given to it names what {@code matched} says. */
        Row matched(Matched matched) {
            this.matched = matched;
            return this;
        }

        /**
         * It takes a value of {@code domain}, not on or off: {@code setter} sets it (from text, read by the domain),
         * {@code said} says it.
         */
        @SuppressWarnings("unchecked")
        <T> Row takesValue(Domain<T> domain, Setter<T> setter, Said said) {
            this.state = null;
            this.domain = domain;
            this.setter = (Setter<Object>) setter;
            this.said = said;
            return this;
        }

        /**
         * An option the machine decides where code makes an access: on or off for the whole program, and per scope of
         * code, matched against the code's class.
         */
        Row scopedByCode() {
            this.perScope = true;
            this.matched = Matched.CODE;
            return this;
        }

        /** A setting per scope, matched against {@code matched}, kept as {@code scoped} gives it. */
        Row perScope(Matched matched, ScopedOf scoped) {
            this.state = null;
            this.perScope = true;
            this.matched = matched;
            this.scoped = scoped;
            return this;
        }

        /**
         * A setting per scope of code that the program's classes are rewritten for, kept in their {@link Rewriting}
         * under the option.
         */
        Row rewritesPerScope() {
            this.phase = Phase.REWRITE;
            return perScope(Matched.CODE, (p, s) -> p.rewriting.scoped(option));
        }

        /** Unset, on where the compiler layer is ({@link #COMPILER_REORDERINGS}). */
        Row partOfLayer() {
            this.partOfLayer = true;
            this.state = (p, s) -> layerOn(s);
            return this;
        }

        /** Means nothing without the compiler layer: refused on where the layer is off everywhere. */
        Row requiresLayer() {
            this.requiresLayer = true;
            return this;
        }

        /**
         * One of a class's treatment's options: a value per class or for the run, kept as rules of its own
         * ({@link Rewriting#treatments}) and described together ({@link #treatmentsDescribed}).
         */
        Row treatment() {
            this.treatment = true;
            return this;
        }
    }

    /** A row for an option that adds behaviours a real JVM may show ({@link Kind#WIDENING}). */
    private static Row widening(String name) {
        return new Row(name, Kind.WIDENING);
    }

    /** A row for a heuristic or a strictness option that leaves behaviours out ({@link Kind#NARROWING}). */
    private static Row narrowing(String name) {
        return new Row(name, Kind.NARROWING);
    }

    /** A row for a parameter of the machine the program sees ({@link Kind#ENVIRONMENT}). */
    private static Row environment(String name) {
        return new Row(name, Kind.ENVIRONMENT);
    }

    /**
     * A row for one of a class's treatment's options ({@link Treatment}): a value per class, read as classes are
     * rewritten, that leaves behaviours out where it trusts a class ({@link Kind#NARROWING}).
     */
    private static <E extends Enum<E>> Row treatment(String name, Domain<E> domain) {
        return new Row(name, Kind.NARROWING)
                .keptWithProgram()
                .matched(Matched.CLASS)
                .treatment()
                .takesValue(
                        domain,
                        (sb, v) -> sb.withRule(named(name), null, v),
                        (p, s) -> null); // Described with the other three ({@link #treatmentsDescribed}).
    }

    /** A row for how far a run or search goes ({@link Kind#LIMIT}). */
    private static Row limit(String name) {
        return new Row(name, Kind.LIMIT);
    }

    /** The constant's name: {@code "LOAD_BUFFERING"}. */
    private final String constant;

    private final int ordinal;
    private final Row row;

    private Option(String constant, Row row) {
        this.constant = constant;
        this.row = row;
        row.option = this;
        this.ordinal = VALUES.size();
        VALUES.add(this);
    }

    /** Every option, in table order. */
    public static Option<?>[] values() {
        return VALUES.toArray(Option<?>[]::new);
    }

    /** The constant's name, as an enum's: {@code "LOAD_BUFFERING"}. */
    public String name() {
        return constant;
    }

    /** Its place in the table, from 0. */
    public int ordinal() {
        return ordinal;
    }

    /** {@code options} as an unmodifiable set in table order. */
    static Set<Option<?>> inTableOrder(java.util.Collection<? extends Option<?>> options) {
        java.util.TreeSet<Option<?>> sorted =
                new java.util.TreeSet<>(java.util.Comparator.comparingInt(Option::ordinal));
        sorted.addAll(options);
        return java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(sorted));
    }

    // Helpers the rows use.

    /** Whether {@code s} is the Java memory model. */
    private static boolean jmm(Settings s) {
        return s.memoryModel == MemoryModel.JMM;
    }

    /** Whether a load may be made after a later store under {@code s}: JMM, the ARM models, x86_64 with the layer. */
    private static boolean weakEnoughToReorderLoads(Settings s) {
        return Set.of(MemoryModel.JMM, MemoryModel.ARM64, MemoryModel.ARM32, MemoryModel.POWER)
                        .contains(s.memoryModel)
                || s.memoryModel == MemoryModel.X86_64 && layerAnywhere(s);
    }

    /** {@code " without it"} under x86_64, whose refusal is for want of the compiler layer. */
    private static String withoutLayer(Settings s) {
        return s.memoryModel == MemoryModel.X86_64 ? " without it" : "";
    }

    /** Whether the compiler layer ({@link #COMPILER_REORDERINGS}) is on in {@code s}. */
    private static boolean layerOn(Settings s) {
        return COMPILER_REORDERINGS.on(null, s);
    }

    /** Whether the compiler layer is on for some class's code: for the whole program, or in some scope. */
    private static boolean layerAnywhere(Settings s) {
        return CodeScopes.anywhere(COMPILER_REORDERINGS, s);
    }

    /** {@link #REAL_IO}'s text, or null for the default. */
    private static String realIoSaid(Program p, Settings s) {
        if (s.realIo.equals(RealIo.DEFAULT)) {
            return null;
        }
        return s.realIo.equals(RealIo.OFF)
                ? "OFF"
                : s.realIo.equals(RealIo.REPORT) ? "REPORT" : s.realIo.equals(RealIo.STRICT) ? "STRICT" : "custom";
    }

    /** {@link #FAULTS} from {@code probability,KIND,...} or {@code probability,THREADS,KIND,...}. */
    private static Sandbox<?> faults(Sandbox<?> sb, String v) {
        List<String> a = Domain.list(v);
        if (a.size() < 2) {
            throw new IllegalArgumentException("faults=PROBABILITY,KIND,... or PROBABILITY,THREADS,KIND,...: " + v);
        }
        boolean threads = !fault(a.get(1));
        double probability;
        try {
            probability = Double.parseDouble(a.get(0));
        } catch (NumberFormatException e) {
            // Not "For input string": what the form is, and what was where the probability goes.
            throw new IllegalArgumentException("the probability comes first (0 to 1), not " + a.get(0) + "; the form is"
                    + " PROBABILITY,KIND,... or PROBABILITY,THREADS,KIND,..., as 0.01,OUT_OF_MEMORY or"
                    + " 0.01,!main,OUT_OF_MEMORY");
        }
        int first = threads ? 2 : 1;
        if (first >= a.size()) {
            // OUT_OF_MEM where a kind goes: taken for a thread pattern, and then no kind is named.
            throw new IllegalArgumentException(a.get(1) + " is no fault ("
                    + String.join(
                            ", ", Arrays.stream(Fault.values()).map(Enum::name).toList())
                    + "), and a thread pattern there needs a kind after it: PROBABILITY,THREADS,KIND,...");
        }
        Fault[] kinds = new Fault[a.size() - first];
        for (int i = first; i < a.size(); i++) {
            try {
                kinds[i - first] = Fault.valueOf(a.get(i).toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("no fault " + a.get(i) + ": one of "
                        + String.join(
                                ", ",
                                Arrays.stream(Fault.values()).map(Enum::name).toList()));
            }
        }
        return sb.faults(probability, threads ? a.get(1) : ThreadNames.ALL, kinds);
    }

    /** {@link #FAULTS}' text, or null if none. */
    private static String faults(Program p, Settings s) {
        if (s.machine.faults().isEmpty()) {
            return null;
        }
        return s.machine.faultProbability() + "," + (s.faultThreads.equals(ThreadNames.ALL) ? "" : s.faultThreads + ",")
                + String.join(
                        ",",
                        s.machine.faults().stream().map(Enum::name).sorted().toList());
    }

    /** {@link #NETWORK_PARTITIONS} from {@code probability,duration,...}: a cluster's only. */
    private static Sandbox<?> networkPartitions(Sandbox<?> sb, String v) {
        if (!(sb instanceof Cluster c)) {
            throw new IllegalArgumentException(
                    "networkPartitions: a cluster's option (between nodes), not a scenario's");
        }
        List<String> a = Domain.list(v);
        return c.networkPartitions(
                Double.parseDouble(a.get(0)),
                a.subList(1, a.size()).stream().map(Domain.DURATION::parse).toArray(Duration[]::new));
    }

    /** {@link #NETWORK_PARTITIONS}' text, or null if none. */
    private static String networkPartitions(Program p, Settings s) {
        return s.machine.partitions() > 0
                ? s.machine.partitions()
                        + s.machine.partitionMillis().stream()
                                .map(ms -> "," + ms + "ms")
                                .collect(Collectors.joining())
                : null;
    }

    // What the table says.

    /** The {@code Sandbox} method's name: {@code "loadBuffering"}. */
    public String text() {
        return row.name;
    }

    public Kind kind() {
        return row.kind;
    }

    public Phase phase() {
        return row.phase;
    }

    public Cost cost() {
        return row.cost;
    }

    /**
     * Whether it is on or off for the whole run ({@code name(boolean)}); else it takes a value, or is a setting per
     * scope ({@link #matched}).
     */
    public boolean onOff() {
        return row.state != null;
    }

    /**
     * What a scope given to it is matched against, or {@link Matched#RUN} for an option of the whole run. A setting
     * per scope that is on or off has {@code name()}, {@code name(boolean)} (for every class no scope names) and
     * {@code name(scope)}; {@code without(option, scope)} turns it off for a scope.
     */
    public Matched matched() {
        return row.matched;
    }

    /**
     * What it gives other options where nothing sets them, while it is on (or given a value): {@code preciseGc} gives
     * {@code gc=0.0}, {@code shortLivedLocals} and {@code heapSize} give {@code preciseGc}. Set off by hand, an option
     * takes off each that implies it.
     */
    public java.util.Map<Option<?>, Object> implies() {
        return java.util.Collections.unmodifiableMap(row.implies);
    }

    /** The values it takes, or null for an on/off switch or a setting per scope. */
    Domain<?> domain() {
        return row.domain;
    }

    /**
     * Whether it also takes a scope of code ({@code name(scope)}, {@code without(option, scope)}): the options decided
     * where code makes an access. On or off for the whole program ({@code name(boolean)}: every class inside, the JDK
     * classes brought inside included), and as the closest scope that names a class gives it for that class's code.
     */
    public boolean codeScoped() {
        return row.perScope && row.scoped == null;
    }

    /**
     * Whether it is a setting per scope that is on or off and is kept as one {@link Scoped} value: the program-wide
     * value and the scopes together ({@link #DEPENDENCY_ORDERING}, {@link #UNSTEPPED_ARRAYS}, {@link #PENDING_LOADS}).
     */
    boolean rooted() {
        return row.scoped != null;
    }

    /** Whether it takes a scope at all: {@link #codeScoped()} or {@link #rooted()}. */
    public boolean scoped() {
        return row.perScope;
    }

    /** Whether, neither set nor on by the edition, it is on where the compiler layer is: the layer's parts and {@link #HOISTED_READS}. */
    boolean partOfLayer() {
        return row.partOfLayer;
    }

    /**
     * The option this one requires on, or null: the parts of the compiler layer that mean nothing without it
     * ({@link #STORE_SCHEDULING}, {@link #LOAD_SCHEDULING}, {@link #LOCK_ELISION}, {@link #LOCK_COARSENING}) require
     * {@link #COMPILER_REORDERINGS}. Not every part: {@link #HOISTED_READS} and {@link #LOAD_BUFFERING} stand alone.
     */
    public Option<?> requires() {
        return row.requiresLayer ? COMPILER_REORDERINGS : null;
    }

    /** Whether {@code s}'s memory model (and what else its acceptance goes by) takes it on. */
    boolean acceptsModel(Settings s) {
        return row.accepts == null || row.accepts.test(s);
    }

    /**
     * Whether {@code model} accepts it on, the rest as by default: a run with it on there isn't refused. An option with
     * a value, or kept with the program, is accepted everywhere.
     */
    public boolean accepts(MemoryModel model) {
        Objects.requireNonNull(model);
        Settings under = Settings.defaults().toBuilder()
                .memoryModel(model)
                .edition(Edition.E2026_12_MINIMAL)
                .build();
        if (rooted()) {
            return acceptsModel(under);
        }
        if (!onOff() || row.phase == Phase.REWRITE && row.accepts == null) {
            return true;
        }
        if (row.phase == Phase.REWRITE) { // Kept with the program: only the model's side.
            return row.accepts.test(under);
        }
        return refusal(null, under.set(this, true)) == null;
    }

    @Override
    public String toString() {
        return row.name;
    }

    // The settings' side, for Sandbox.

    /** Whether this on/off switch is on: as set, else as the model has it ({@link Phase#REWRITE}: as the program has it). */
    boolean on(Program p, Settings s) {
        if (rooted()) {
            return inUse(p, s);
        }
        if (row.phase == Phase.REWRITE) {
            return row.state.of(p, s);
        }
        Object set = s.rules.user(this);
        return set != null ? (Boolean) set : byDefault(p, s);
    }

    /** For a setting per scope: whether it is given anywhere, as anything but off. */
    private boolean inUse(Program p, Settings s) {
        Scoped<Boolean> v = row.scoped.of(p, s);
        if (v.root() != null
                ? !Boolean.FALSE.equals(v.root())
                : row.phase == Phase.RUN && s.fromEdition().contains(this)) {
            return true;
        }
        return v.entries().stream().anyMatch(e -> !Boolean.FALSE.equals(e.value()));
    }

    /**
     * Unset, as the edition ({@link Settings#fromEdition}) and the model have it: never on where it would be
     * refused. One kept with the program is in force as the program has it; this is what the edition gives it.
     */
    private boolean byDefault(Program p, Settings s) {
        if (s.fromEdition().contains(this)) {
            return true;
        }
        return row.phase == Phase.REWRITE ? false : row.state.of(p, s) && acceptsModel(s);
    }

    /** Why {@code s} can't be run with this on (as "loadBuffering() needs ..."), or null if it can. */
    String refusal(Program p, Settings s) {
        if (rooted()) {
            return row.accepts == null || !inUse(p, s) || row.accepts.test(s) ? null : row.refusal.apply(s);
        }
        if (!onOff() || !on(p, s) && !(codeScoped() && CodeScopes.givenOn(this, s))) {
            return null;
        }
        Option<?> needs = requires();
        if (needs != null && !CodeScopes.anywhere(needs, s)) {
            return row.name + "() requires " + needs.row.name + "(), which is off: turn " + needs.row.name
                    + "() on, or use an edition that has it on" + " (Edition.E2026_12_TYPICAL)";
        }
        return acceptsModel(s) ? null : row.refusal.apply(s);
    }

    /** This switch in {@link Sandbox#describe()}: null if as by default, else as the call that sets it. */
    String described(Program p, Settings s) {
        if (rooted()) { // As the calls that set it: the program-wide value, then each scope.
            return row.scoped
                    .of(p, s)
                    .described(
                            row.name, row.phase == Phase.RUN && s.fromEdition().contains(this));
        }
        if (this == INTERRUPTS && on(p, s) && !s.interruptThreads.equals(ThreadNames.ALL)) {
            return row.name + "=" + s.interruptThreads;
        }
        if (onOff()) {
            boolean on = on(p, s);
            // On by what implies it (preciseGc under shortLivedLocals): that one is said.
            String root = on == byDefault(p, s) || on && s.implied(this) ? null : on ? row.name : row.name + "=false";
            String scoped = s.rules.scoped(this, false).described(row.name); // As name(scope) name(scope)=false.
            return root == null ? scoped : scoped == null ? root : root + " " + scoped;
        }
        if (this == MEMORY_MODEL) {
            return modelScopes(s);
        }
        String v = row.said.of(p, s);
        return v == null ? null : row.name + "=" + v;
    }

    /**
     * {@code p} and {@code s} in {@link Sandbox#describe()}'s form: the model, the edition ({@link Edition#text()}),
     * then each option not as they give it, in table order.
     */
    static String describe(Program p, Settings s) {
        List<String> d = new ArrayList<>();
        d.add(s.memoryModel.name());
        d.add(s.edition.text());
        d.addAll(treatmentsDescribed(s));
        for (Option<?> w : values()) {
            String said = w.described(p, s);
            if (said != null) {
                d.add(said);
            }
        }
        return String.join(" ", d);
    }

    /**
     * The USER layer's treatment rules, in the order given: four rules at one scope (or for the run) that make a preset
     * as {@code treat(scope)=PRESET}, any other as {@code steps(scope)=AT_CALLS}.
     */
    static List<String> treatmentsDescribed(Settings s) {
        List<String> d = new ArrayList<>();
        java.util.Set<Object> done = new java.util.HashSet<>();
        List<Rules.Rule> rules = s.rules.rules().stream()
                .filter(r -> r.layer() == Rules.Layer.USER && r.option().treatment())
                .toList();
        for (Rules.Rule r : rules) {
            if (!done.add(java.util.Arrays.asList(r.option(), r.scope()))) {
                continue;
            }
            Object[] four = new Object[4];
            for (Rules.Rule q : rules) {
                if (java.util.Objects.equals(q.scope(), r.scope())) {
                    four[q.option().ordinal() - STATE.ordinal()] = q.value();
                }
            }
            Treatment preset = null;
            for (Treatment t : Treatment.values()) {
                if (t.state() == four[0]
                        && t.steps() == four[1]
                        && t.ordering() == four[2]
                        && t.concurrentUse() == four[3]) {
                    preset = t;
                }
            }
            String scope = r.scope() == null ? "" : "(" + r.scope() + ")";
            if (preset != null) {
                if (done.add(java.util.Arrays.asList("treat", r.scope()))) {
                    d.add("treat" + scope + "=" + preset.name());
                }
                for (Option<?> o : List.of(STATE, STEPS, ORDERING, CONCURRENT_USE)) {
                    done.add(java.util.Arrays.asList(o, r.scope()));
                }
            } else {
                d.add(r.option().row.name + scope + "=" + r.value());
            }
        }
        return d;
    }

    /** The first refusal of {@code s}'s options, in table order, or null. */
    static String firstRefusal(Program p, Settings s) {
        for (Option<?> w : values()) {
            String why = w.refusal(p, s);
            if (why != null) {
                return why;
            }
        }
        return null;
    }

    /** Whether it is one of a class's treatment's options ({@link #STATE} to {@link #CONCURRENT_USE}). */
    public boolean treatment() {
        return row.treatment;
    }

    /**
     * Whether its scopes are kept as rules of their own, each with a value of its {@link Domain}: the treatment options
     * and {@link #MEMORY_MODEL}.
     */
    boolean valuePerScope() {
        return row.treatment || this == MEMORY_MODEL;
    }

    /** {@link #MEMORY_MODEL}'s scopes in the USER layer, as {@code memoryModel(org.lib.**)=SEQUENTIAL}, or null. */
    private static String modelScopes(Settings s) {
        List<String> d = new ArrayList<>();
        for (Rules.Rule r : s.rules.userScopes(MEMORY_MODEL)) {
            d.add("memoryModel(" + r.scope() + ")=" + r.value());
        }
        return d.isEmpty() ? null : String.join(" ", d);
    }

    /**
     * Why the USER layer's scoped rules of the memory model can't be: a scope's model is SEQUENTIAL or the run's, as
     * the machine runs one model. Null if they can.
     */
    static String modelScopesRefused(Settings s) {
        for (Rules.Rule r : s.rules.userScopes(MEMORY_MODEL)) {
            if (r.value() != MemoryModel.SEQUENTIAL && r.value() != s.memoryModel) {
                return "memoryModel(" + r.scope() + ")=" + r.value() + " is refused: a scope may only make fields"
                        + " stronger, as the machine runs one model (" + s.memoryModel + "): give it SEQUENTIAL, or "
                        + s.memoryModel + " to undo a wider scope";
            }
        }
        return null;
    }

    // By name, for the front ends.

    /** The option named {@code option} ({@link #text()}) in any case, or an exception that lists them. */
    public static Option<?> named(String option) {
        for (Option<?> w : values()) {
            if (w.row.name.equalsIgnoreCase(option)) {
                return w;
            }
        }
        throw new IllegalArgumentException("no option " + option + ": one of "
                + String.join(", ", Arrays.stream(values()).map(Option::text).toList()));
    }

    /** This option on or off in {@code sandbox}; one that takes a value is refused. */
    <S extends Sandbox<S>> S set(S sandbox, boolean on) {
        if (!onOff() && !rooted()) {
            throw new IllegalArgumentException(row.name + " takes a value (" + row.name + "=VALUE), not on or off");
        }
        return sandbox.with(this, on);
    }

    /**
     * This option with {@code value} in {@code sandbox}, typed: an on/off switch or a setting per scope with a
     * {@link Boolean} (its value for the run), one that takes a value through its setter.
     */
    @SuppressWarnings("unchecked")
    <S extends Sandbox<S>> S setValue(S sandbox, T value) {
        Objects.requireNonNull(value, row.name);
        if (onOff() || rooted() || codeScoped()) {
            return set(sandbox, (Boolean) value);
        }
        return (S) row.setter.set(sandbox, value);
    }

    /**
     * This option with {@code value} for the run in {@code sandbox}: {@code "true"} or {@code "false"} for an on/off
     * one or one that takes scopes; for {@link #INTERRUPTS}, a glob of thread names; else a value of its domain. A
     * scope's value is {@link #with(Sandbox, String)}'s: {@code name(scope)=value}.
     */
    @SuppressWarnings("unchecked")
    public <S extends Sandbox<S>> S set(S sandbox, String value) {
        String t = value.trim();
        boolean onOrOff = t.equals("true") || t.equals("false");
        if (onOrOff && (onOff() || rooted())) {
            return set(sandbox, t.equals("true"));
        }
        if (this == INTERRUPTS) {
            return sandbox.interrupts(value);
        }
        if (valuePerScope()) {
            try {
                Object v = row.domain.parse(t);
                return row.treatment ? sandbox.withRule(this, null, v) : (S) row.setter.set(sandbox, v);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(row.name + "=" + value + ": " + e.getMessage(), e);
            }
        }
        if (scoped()) {
            throw new IllegalArgumentException(row.name + ": true or false for the run, or " + row.name + "(scope) or "
                    + row.name + "(scope)=false for a scope, not " + row.name + "=" + value);
        }
        if (onOff()) {
            throw new IllegalArgumentException(row.name + " is on or off: " + row.name + ", " + row.name + "=true or "
                    + row.name + "=false, not " + row.name + "=" + value);
        }
        try {
            return (S) row.setter.set(sandbox, row.domain.parse(value));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(row.name + "=" + value + ": " + e.getMessage(), e);
        }
    }

    /**
     * {@code sandbox} with the treatment rule {@code rule}, {@code scope=PRESET}: {@code com.acme.**=THREAD_SAFE}
     * ({@link Sandbox#treat}). What the CLI's {@code --treat} and the annotations' {@code treat} take: sugar for
     * {@code treat(scope)=PRESET} ({@link #with(Sandbox, String)}).
     */
    public static <S extends Sandbox<S>> S treat(S sandbox, String rule) {
        int eq = rule.lastIndexOf('=');
        if (eq < 0) {
            throw new IllegalArgumentException(
                    "a treatment is scope=PRESET (com.acme.**=" + Treatment.THREAD_SAFE + "), not " + rule);
        }
        return with(
                sandbox,
                "treat(" + rule.substring(0, eq).trim() + ")="
                        + rule.substring(eq + 1).trim());
    }

    /**
     * A rule as text, in the one grammar every surface takes and {@link Sandbox#describe()} prints:
     * {@code name[(scope)][=value]}, a bare name meaning {@code =true}; and {@code treat(scope)=PRESET}, the four rules
     * of a preset ({@code treat=PRESET} for the run).
     *
     * @param scope null for the run
     * @param value null for a bare name
     */
    record RuleText(String name, String scope, String value) {
        static RuleText parse(String text) {
            Objects.requireNonNull(text, "a rule, as text: name, name=value, name(scope) or name(scope)=value");
            String t = text.trim();
            int open = t.indexOf('(');
            int eq = t.indexOf('=');
            if (open >= 0 && (eq < 0 || open < eq)) {
                int close = t.indexOf(')', open);
                String rest = close < 0 ? null : t.substring(close + 1).trim();
                if (rest == null || !rest.isEmpty() && !rest.startsWith("=") || close == open + 1) {
                    throw new IllegalArgumentException(
                            "a rule is name, name=value, name(scope) or name(scope)=value, not " + text);
                }
                return new RuleText(
                        t.substring(0, open).trim(),
                        t.substring(open + 1, close).trim(),
                        rest.isEmpty() ? null : rest.substring(1).trim());
            }
            return eq < 0
                    ? new RuleText(t, null, null)
                    : new RuleText(
                            t.substring(0, eq).trim(), null, t.substring(eq + 1).trim());
        }

        @Override
        public String toString() {
            return name + (scope == null ? "" : "(" + scope + ")") + (value == null ? "" : "=" + value);
        }
    }

    /**
     * {@code sandbox} with the rule {@code rule} ({@link RuleText}): {@code "loadBuffering"} (on),
     * {@code "loadBuffering=false"}, {@code "processors=4"}, {@code "hoistedReads(com.acme.**)=false"},
     * {@code memoryModel(org.lib.**)=SEQUENTIAL}, {@code treat(com.acme.cache.**)=UNDER_TEST}.
     */
    public static <S extends Sandbox<S>> S with(S sandbox, String rule) {
        RuleText r = RuleText.parse(rule);
        if (r.name().equals("treat")) {
            Treatment t = preset(rule, r.value());
            return r.scope() == null
                    ? sandbox.withRule(STATE, null, t.state())
                            .withRule(STEPS, null, t.steps())
                            .withRule(ORDERING, null, t.ordering())
                            .withRule(CONCURRENT_USE, null, t.concurrentUse())
                    : sandbox.treat(t, r.scope());
        }
        Option<?> w = parse(rule);
        if (r.scope() == null) {
            return r.value() == null ? w.set(sandbox, true) : w.set(sandbox, r.value());
        }
        if (w.valuePerScope()) {
            try {
                return sandbox.withRule(w, r.scope(), w.row.domain.parse(r.value()));
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(rule + ": " + e.getMessage(), e);
            }
        }
        String on = r.value() == null ? "true" : r.value();
        if (!on.equals("true") && !on.equals("false")) {
            throw new IllegalArgumentException(rule + ": a scope's value is true or false");
        }
        return sandbox.with(w, r.scope(), on.equals("true"));
    }

    private static Treatment preset(String rule, String value) {
        if (value == null) {
            throw new IllegalArgumentException(rule + ": treat takes a preset: treat(scope)=PRESET");
        }
        try {
            return Treatment.valueOf(value.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(rule + ": no treatment " + value + ": one of "
                    + String.join(
                            ", ",
                            Arrays.stream(Treatment.values())
                                    .map(Treatment::name)
                                    .toList()));
        }
    }

    /**
     * The option {@code rule} names ({@link RuleText}), or an exception saying why it can't be: no such option, a
     * value missing, or a scope it doesn't take. The value itself is checked when set. Null for {@code treat}, the four
     * treatment options' preset.
     */
    public static Option<?> parse(String rule) {
        RuleText r = RuleText.parse(rule);
        if (r.name().equals("treat")) {
            preset(rule, r.value());
            return null;
        }
        Option<?> w = named(r.name());
        if (r.scope() != null && !w.scoped() && !w.valuePerScope()) {
            throw new IllegalArgumentException(w.row.name + " takes no scope: " + w.row.name + "=VALUE, not " + rule);
        }
        if (r.scope() != null && w.valuePerScope() && r.value() == null) {
            throw new IllegalArgumentException(w.row.name + "(scope) takes a value: " + w.row.name + "(scope)=VALUE");
        }
        if (r.value() == null && !w.onOff() && !w.rooted() && !(w.scoped() && r.scope() != null)) {
            throw new IllegalArgumentException(w.row.name + " takes a value: " + w.row.name + "=VALUE");
        }
        return w;
    }

    /** {@code sandbox} with {@code option} ({@code name} or {@code name(scope)}) off: an on/off switch, or one scope of one. */
    public static <S extends Sandbox<S>> S without(S sandbox, String option) {
        RuleText r = RuleText.parse(option);
        if (r.value() != null) {
            throw new IllegalArgumentException("without takes name or name(scope), not " + option);
        }
        Option<?> w = named(r.name());
        if (r.scope() != null) {
            if (!w.scoped()) {
                throw new IllegalArgumentException(w.row.name + " takes no scope: " + option);
            }
            return sandbox.with(w, r.scope(), false);
        }
        if (!w.onOff() && !w.rooted()) {
            throw new IllegalArgumentException(
                    w.row.name + " takes a value (" + w.row.name + "=VALUE), so can't be left out");
        }
        return w.set(sandbox, false);
    }

    // describe()'s lines, read back: what a replay compares.

    /** Whether a {@link Sandbox#describe()} line, a schedule's options, says {@link #BUSY_TIME} is on; false for null. */
    static boolean busyTimeOn(String line) {
        return line != null && describedRules(line).contains(BUSY_TIME.row.name + "=true");
    }

    /**
     * A {@link Sandbox#describe()} line as the set of rules it says, each as {@code name(scope)=value} or
     * {@code name=value}, so that two lines saying the same rules in another order or form are equal. Reads this
     * release's grammar and the older forms a schedule may record: {@code name(false)}, {@code name(v)},
     * {@code name(s1,s2=false)}, {@code treat(scope=PRESET)}, {@code jdkClasses(..)}, {@code jdkConcurrency},
     * {@code racyJdkCollections}, {@code racyJdkText}, {@code sequentiallyConsistent(..)}, {@code unmodelledArrays(..)}
     * and {@code -Ddetermino.checkConfinedUse=false}; an option said with what it implies ({@code gc(0.0) preciseGc})
     * is the option alone. A token it can't read is kept as it is, compared as text.
     */
    static java.util.Set<String> describedRules(String line) {
        String[] tokens = line.trim().split("\\s+");
        java.util.Set<String> out = new java.util.TreeSet<>();
        String model = tokens.length > 0 ? tokens[0] : "";
        for (int i = 0; i < tokens.length; i++) {
            if (i < 2) {
                out.add("#" + i + "=" + tokens[i]); // The model and the edition.
                continue;
            }
            try {
                out.addAll(described(tokens[i], model));
            } catch (IllegalArgumentException e) {
                out.add(tokens[i]);
            }
        }
        // What an option implies, said beside it by an older describe(), is the option's.
        for (Option<?> w : values()) {
            if (out.contains(w.row.name + "=true")) {
                for (var e : w.implies().entrySet()) {
                    out.remove(e.getKey().row.name + "=" + text(e.getKey(), e.getValue()));
                    out.remove(e.getKey().row.name + "=" + e.getValue());
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static String text(Option<?> o, Object v) {
        return o.row.domain == null ? String.valueOf(v) : ((Domain<Object>) o.row.domain).text(v);
    }

    /** One token of a described line as rules ({@link #describedRules}). */
    private static List<String> described(String token, String model) {
        List<String> out = new ArrayList<>();
        switch (token) {
            case "-Ddetermino.checkConfinedUse=false" -> {
                return List.of("concurrentUse(**)=EXPLORED");
            }
            case "jdkConcurrency" -> {
                return underTest(nz.rd.determino.internal.edition.E2026_12.CONCURRENCY);
            }
            case "racyJdkCollections" -> {
                return underTest(nz.rd.determino.internal.edition.E2026_12.RACY_COLLECTIONS);
            }
            case "racyJdkText" -> {
                return underTest(nz.rd.determino.internal.edition.E2026_12.RACY_TEXT);
            }
            case "sequentiallyConsistent" -> {
                return List.of("memoryModel(**)=SEQUENTIAL");
            }
            default -> {}
        }
        if (token.startsWith("-D")) {
            throw new IllegalArgumentException(token); // A property this release doesn't have: as text.
        }
        int open = token.indexOf('(');
        String name = open < 0 ? token.replaceFirst("=.*", "") : token.substring(0, open);
        boolean legacy = open >= 0 && token.endsWith(")");
        if (!legacy) {
            RuleText r = RuleText.parse(token);
            if (r.name().equals("treat")) {
                return List.of(r.toString());
            }
            Option<?> w = named(r.name());
            return List.of(new RuleText(w.row.name, r.scope(), r.value() == null ? "true" : r.value()).toString());
        }
        String inner = token.substring(open + 1, token.length() - 1);
        List<String> parts = List.of(inner.split(","));
        switch (name) {
            case "jdkClasses" -> {
                return underTest(parts);
            }
            case "sequentiallyConsistent" -> {
                for (String p : parts) {
                    int eq = p.lastIndexOf('=');
                    out.add(
                            eq < 0
                                    ? "memoryModel(" + p + ")=SEQUENTIAL"
                                    : "memoryModel(" + p.substring(0, eq) + ")="
                                            + (p.endsWith("=false") ? model : "SEQUENTIAL"));
                }
                return out;
            }
            case "unmodelledArrays" -> name = "unsteppedArrays";
            default -> {}
        }
        if (name.equals("treat")) {
            for (String p : parts) {
                int eq = p.lastIndexOf('=');
                out.add(eq < 0 ? "treat=" + p : "treat(" + p.substring(0, eq) + ")=" + p.substring(eq + 1));
            }
            return out;
        }
        Option<?> w = named(name);
        if (w.valuePerScope()) {
            for (String p : parts) {
                int eq = p.lastIndexOf('=');
                out.add(
                        eq < 0
                                ? w.row.name + "=" + p
                                : w.row.name + "(" + p.substring(0, eq) + ")=" + p.substring(eq + 1));
            }
            return out;
        }
        if (w.scoped() && !inner.equals("true") && !inner.equals("false")) {
            for (String p : parts) {
                int eq = p.lastIndexOf('=');
                out.add(
                        eq < 0
                                ? w.row.name + "(" + p + ")=true"
                                : w.row.name + "(" + p.substring(0, eq) + ")=" + p.substring(eq + 1));
            }
            return out;
        }
        return List.of(w.row.name + "=" + inner); // name(false), name(4), interrupts(glob).
    }

    private static List<String> underTest(List<String> scopes) {
        return scopes.stream()
                .map(c -> "treat(" + c + ")=" + Treatment.UNDER_TEST)
                .toList();
    }

    // Values from text.

    /** Whether {@code v} names a {@link Fault}. */
    private static boolean fault(String v) {
        try {
            Fault.valueOf(v.trim().toUpperCase(Locale.ROOT));
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String rules(List<String> rules) {
        return rules.isEmpty() ? null : String.join(",", rules);
    }

    /** Domains of the rows' own, in a class of their own so that they are made before the constants that use them. */
    private static final class Values {
        /** {@link #REAL_IO}'s values: {@code OFF}, {@code DEFAULT}, {@code REPORT} or {@code STRICT}, any case. */
        static final Domain<RealIo> REAL_IO = Domain.of(
                "OFF, DEFAULT, REPORT or STRICT",
                v -> switch (v.toUpperCase(Locale.ROOT)) {
                    case "OFF" -> RealIo.OFF;
                    case "DEFAULT" -> RealIo.DEFAULT;
                    case "REPORT" -> RealIo.REPORT;
                    case "STRICT" -> RealIo.STRICT;
                    default -> throw new IllegalArgumentException("OFF, DEFAULT, REPORT or STRICT");
                },
                r -> r.equals(RealIo.OFF)
                        ? "OFF"
                        : r.equals(RealIo.REPORT) ? "REPORT" : r.equals(RealIo.STRICT) ? "STRICT" : "DEFAULT");
    }
}
