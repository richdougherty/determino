package nz.rd.determino.internal.sandbox;

import java.time.ZoneId;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.RealIo;
import nz.rd.determino.internal.scope.ScopeTable;

/**
 * Everything a run's {@link Machine} reads, fixed before it is made: the {@link MachineOptions} a scenario keeps, and
 * what the run works out from the rest of its settings and the program, grouped by the parts that read it. The
 * scenario's options stay a record of their own because they are copied, one setting at a time, as a scenario is
 * configured; the rest is made once per run, by {@code Sandbox.machine}.
 */
public record MachineConfig(
        MachineOptions options, MemoryConfig memory, JvmConfig jvm, WorldConfig world, RecordingConfig recording) {
    /**
     * {@code Runtime.availableProcessors()} where nothing sets it: the least that gives the common pool two workers. With
     * one, no two of its tasks race.
     */
    public static final int PROCESSORS = 3;

    /**
     * The memory model and its anomalies: what the model, {@link Memory}, {@link Tso} and the {@link CompilerLayer}
     * read.
     *
     * @param anomalies those on for some class's code: with {@code codeScopes}, those whose barriers and bookkeeping
     *     the run keeps; without, those on for every class
     * @param codeScopes null unless some anomaly is given per scope of code: then whether one applies at an access is
     *     asked here, of the class whose code makes it
     * @param incoherentPlainReads plain reads of one location by one thread may go backwards (the JMM's letter)
     * @param wordTearing on a 32-bit JVM ({@code Sandbox.wordTearing}): a plain, non-volatile {@code long} or {@code
     *     double} field or array element is read and written as two 32-bit halves, each its own step and each a whole
     *     access of the location as the model has it. Volatile, opaque and stronger accesses stay whole.
     * @param unalignedTearing ({@code Sandbox.unalignedTearing}) under SEQUENTIAL and X86_64, a plain or ordered
     *     {@code Unsafe} access to a primitive array across elements and not aligned to its own width (which may cross
     *     a cache line, where x86 makes it two accesses) is a step per element it covers; off, it is one step
     * @param historyDepth how many of a location's latest writes a read may go back over, and a write be placed before
     *     (2+2W), under the JMM and ARM ({@code Sandbox.historyDepth})
     * @param dependencyOrdering whether the JMM orders dependencies for every class no scope names
     *     ({@code Sandbox.dependencyOrdering(boolean)})
     * @param scopes the scenario's memory settings per scope ({@code Sandbox.dependencyOrdering}), over the JDK's
     * @param strictJdk ({@code Scenario.strictJdk}) a call into a JDK class not reviewed ({@code
     *     JdkTable#reviewed}) ends the run; off, it is a full fence
     */
    public record MemoryConfig(
            MemoryModel model,
            Set<ScopedAnomaly> anomalies,
            ScopedAnomaly.Scopes codeScopes,
            boolean incoherentPlainReads,
            boolean wordTearing,
            boolean unalignedTearing,
            int historyDepth,
            boolean dependencyOrdering,
            ScopeTable scopes,
            boolean strictJdk) {
        public MemoryConfig {
            anomalies = Collections.unmodifiableSet(
                    anomalies.isEmpty() ? EnumSet.noneOf(ScopedAnomaly.class) : EnumSet.copyOf(anomalies));
        }

        /** Whether {@code anomaly} is on for some class's code (for every class, without {@link #codeScopes}). */
        boolean on(ScopedAnomaly anomaly) {
            return anomalies.contains(anomaly);
        }
    }

    /**
     * The JVM inside, as the program sees it: never the host's.
     *
     * @param realIo what a run's thread reaching real I/O inside the JDK does
     * @param spuriousWakeups a park, wait or timed wait may return with nothing having woken it
     * @param processors {@code Runtime.availableProcessors()} ({@code Scenario.processors})
     * @param identityHashBits how many bits identity hashes have ({@code Sandbox.identityHashBits}); 0: 31
     * @param bulkCopyOrder a non-overlapping {@code System.arraycopy} goes either way, a choice ({@code Sandbox.bulkCopyOrder})
     * @param platform the machine the run pretends to be ({@code Sandbox.platform}); null: Linux on amd64
     * @param carriers how many carriers virtual threads run on ({@code Sandbox.virtualThreads}); 0: as many as the
     *     processors
     * @param monitorsPin whether a virtual thread blocking in or on a monitor keeps its carrier (pinned), as on JDK 21;
     *     from JDK 24 (JEP 491) it gives it up. By default it pins, whatever the host's JDK: a run replays the same on
     *     any host.
     * @param shutdownHooks off ({@code shutdownHooks(false)}): hooks register and remove, but never run
     * @param loopRules what the scenario says about its loops ({@code Sandbox.spinLoop}, {@code workingLoop},
     *     {@code spinHeuristic})
     * @param timeZone the default time zone ({@code Scenario.timeZone})
     * @param locale the default locale ({@code Scenario.locale})
     */
    public record JvmConfig(
            RealIo realIo,
            boolean spuriousWakeups,
            int processors,
            nz.rd.determino.Platform platform,
            int identityHashBits,
            boolean bulkCopyOrder,
            int carriers,
            boolean monitorsPin,
            boolean shutdownHooks,
            LoopRules loopRules,
            ZoneId timeZone,
            Locale locale) {}

    /**
     * The world outside the nodes' JVMs.
     *
     * @param nodeProperties each node's configured system properties, by node name: the same in each life
     * @param nodeEnv each node's configured environment, by node name
     * @param directorySync off: a rename or delete is durable at once. On: it is durable once its directories are
     *     synced, or a later sync of a new or resized file commits the journal it is in; a power cut keeps the oldest
     *     of the rest, as many as the oracle says, and undoes the others newest first ({@link Disks}).
     * @param writebackMillis the operating system's writeback: data last changed at least this long ago (virtual
     *     milliseconds) has reached the disk when a crash or power cut comes ({@code Long.MAX_VALUE}: never)
     */
    public record WorldConfig(
            Map<String, Map<String, String>> nodeProperties,
            Map<String, Map<String, String>> nodeEnv,
            boolean directorySync,
            long writebackMillis) {
        public WorldConfig {
            nodeProperties = Map.copyOf(nodeProperties);
            nodeEnv = Map.copyOf(nodeEnv);
        }
    }

    /**
     * What the run records, if the scenario is recording.
     *
     * @param notes where notes go ({@code Guest.note}, {@code noteThreads}); null: nowhere
     * @param sink where events go as a trace ({@code Sandbox.recording}); null: nowhere
     * @param logs whether the program's {@code java.util.logging} records are recorded ({@code Sandbox.recordLogs})
     */
    public record RecordingConfig(Consumer<String> notes, Recorder.Sink sink, boolean logs) {}
}
