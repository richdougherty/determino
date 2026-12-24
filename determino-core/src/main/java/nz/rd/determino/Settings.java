package nz.rd.determino;

import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.sandbox.LoopRules;
import nz.rd.determino.internal.sandbox.MachineConfig;
import nz.rd.determino.internal.sandbox.MachineOptions;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.internal.scope.ScopeTable;
import nz.rd.determino.internal.scope.Scoped;
import nz.rd.determino.internal.scope.ThreadNames;

/**
 * Everything about a sandbox besides how its program's classes are rewritten ({@link Program}): the memory model, the
 * edition, what may happen to a run from outside, the clock, disks, processes and recording. Immutable: every field
 * is final, and a changed copy is made through {@link #toBuilder()}, so a {@link Scenario} or {@link Cluster} can be
 * shared and derived from freely.
 */
final class Settings {
    /**
     * The rules of the options read as a run is made ({@link Option.Phase#RUN}), the memory model and the edition
     * (the EDITION layer): what {@link #memoryModel}, {@link #edition} and every option's value here come from.
     */
    final Rules rules;
    /** The memory model in force: {@link Rules#model()}. */
    final MemoryModel memoryModel;
    /** The edition ({@link Sandbox#edition(Edition)}): {@link Rules#edition()}. */
    final Edition edition;
    /**
     * Whether the edition was chosen: by {@link Sandbox#edition(Edition)} or by the build's property ({@link
     * Edition#PROPERTY}). Not chosen, a factory's sandbox has {@link Edition#LATEST}.
     */
    final boolean editionChosen;
    /** What the machine itself is told: interrupts, faults, the network, the collector. */
    final MachineOptions machine;
    /** Virtual nanoseconds a run may last ({@link Engine#NEVER}: no limit). */
    final long timeLimit;
    /** Steps a run may take before it ends as {@code STEP_LIMIT}; 0 for the engine's default. */
    final long stepLimit;
    /** The threads {@code Sandbox.faults} names, as given. */
    final String faultThreads;
    /** The threads {@code Sandbox.interrupts} names, as given. */
    final String interruptThreads;
    /**
     * Methods ({@code pkg.Class#method}, {@code pkg.Class#*}) where a thread about to step counts as waiting: time may
     * pass there.
     */
    final List<String> waitingIn;
    /** System properties every program (every node) starts with. */
    final Map<String, String> properties;
    /** Environment variables every program (every node) starts with. */
    final Map<String, String> env;
    /** Files on every host's disk when the run starts, by normalised path. */
    final Map<String, String> files;
    /** How long the operating system holds data before writing it back ({@code Sandbox.diskWriteback}). */
    final long writebackMillis;
    /** Where a recording run's notes go, or null. */
    final Consumer<String> notes;
    /** Where each run is recorded as a trace, or null. */
    final Recording recording;
    /** Whether {@code java.util.logging}'s records are recorded too. */
    final boolean recordingLogs;
    /** An order between events that every run holds, or null. */
    final Order order;

    /** Where snapshots of a long run go, or null; and how often. */
    final Path snapshots;

    final Duration snapshotEvery;
    /** The policy for JDK code that would reach the real outside world. */
    final RealIo realIo;
    /** What {@code Runtime.availableProcessors()} says inside: the scenario's, not the host's. */
    final int processors;
    /** The machine the run pretends to be ({@code Sandbox.platform}); null: Linux on amd64, as ever. */
    final Platform platform;
    /** Whether the USER layer's memory model is {@link #platform}'s or the build's, not a call's: a platform's replaces it. */
    final boolean modelYields;
    /** How many bits an identity hash has ({@code Sandbox.identityHashBits}); 0: HotSpot's 31. */
    final int identityHashBits;
    /**
     * Virtual threads' carriers (0: as many as the processors), and the JDK whose pinning they have: JDK 21's by
     * default, the most deployed JDK with virtual threads, never the host's, so a run replays the same on any host.
     */
    final int carriers;

    final int virtualThreadJdk;
    /** The default time zone and locale inside: the scenario's, not the host's. */
    final ZoneId timeZone;

    final Locale locale;
    /**
     * {@code Sandbox.spinLoop}, {@code workingLoop}, {@code aggressiveSpins}; its heuristic is {@link
     * Option#SPIN_HEURISTIC}'s.
     */
    final LoopRules loopRules;
    /** {@link #codeScopes()}, once worked out (a cache: the same for equal fields). */
    private CodeScopes code;

    private Settings(Builder b) {
        this.rules = b.rules;
        this.memoryModel = b.rules.model();
        this.edition = b.rules.edition();
        this.editionChosen = b.editionChosen;
        this.machine = b.machine;
        this.timeLimit = b.timeLimit;
        this.stepLimit = b.stepLimit;
        this.faultThreads = b.faultThreads;
        this.interruptThreads = b.interruptThreads;
        this.waitingIn = b.waitingIn;
        this.properties = b.properties;
        this.env = b.env;
        this.files = b.files;
        this.writebackMillis = b.writebackMillis;
        this.notes = b.notes;
        this.recording = b.recording;
        this.recordingLogs = b.recordingLogs;
        this.order = b.order;
        this.snapshots = b.snapshots;
        this.snapshotEvery = b.snapshotEvery;
        this.realIo = b.realIo;
        this.processors = b.processors;
        this.platform = b.platform;
        this.modelYields = b.modelYields;
        this.identityHashBits = b.identityHashBits;
        this.carriers = b.carriers;
        this.virtualThreadJdk = b.virtualThreadJdk;
        this.timeZone = b.timeZone;
        this.locale = b.locale;
        this.loopRules = b.loopRules;
    }

    /**
     * The defaults; the real-I/O policy from {@code -Ddetermino.realIo} as it is now. (The edition and the model
     * from {@code -Ddetermino.edition} and {@code -Ddetermino.memoryModel} are set by the factories:
     * {@link Sandbox#fromBuild}.)
     */
    static Settings defaults() {
        return new Builder().build();
    }

    /** The defaults, with {@code rules}: for working out what rules give ({@link Rules#editionOn()}). */
    static Settings of(Rules rules) {
        return new Builder().rules(rules).build();
    }

    /** A builder that starts from these settings: what every change goes through. */
    Builder toBuilder() {
        return new Builder(this);
    }

    // The on/off options and their scopes.

    /** A copy with {@code w} set on or off, for the run. */
    Settings set(Option<?> w, boolean on) {
        return toBuilder().rules(rules.with(w, null, on)).build();
    }

    /** A copy with {@code w} unset for the run: as the edition and the memory model have it. */
    Settings unset(Option<?> w) {
        return toBuilder().rules(rules.unset(w)).build();
    }

    /** A copy with {@code w} given {@code on} in {@code scope} (checked by the caller), last. */
    Settings scoped(Option<?> w, String scope, boolean on) {
        return toBuilder().rules(rules.with(w, scope, on)).build();
    }

    /** A copy with {@code w} given in no scope. */
    Settings unscoped(Option<?> w) {
        Rules r = rules.unscoped(w);
        return r == rules ? this : toBuilder().rules(r).build();
    }

    /** The options given per scope of code, for the machine; null if none is given in any scope. */
    CodeScopes codeScopes() {
        if (!rules.anyUserScopes(Option::codeScoped)) {
            return null;
        }
        CodeScopes c = code;
        if (c == null) {
            c = new CodeScopes(this);
            code = c;
        }
        return c;
    }

    /** Whether the on/off switch {@code w}, kept with the settings, is on: as set, else as the memory model has it. */
    boolean on(Option<?> w) {
        return w.on(null, this);
    }

    /**
     * Whether {@code w}, neither set nor on by the edition, is on wherever the compiler layer is: its parts and
     * {@link Option#HOISTED_READS}. With the layer given per scope, such an option follows it class by class.
     */
    boolean followsLayer(Option<?> w) {
        return w.partOfLayer() && rules.user(w) == null && !fromEdition().contains(w);
    }

    /**
     * The options the edition gives here: each their table has on under the memory model that these settings, with
     * the table's others on and those set as set, don't refuse (a part of the compiler layer, with the layer set
     * off). An option set explicitly may be among them (it is as set): this is what the edition gives, for
     * {@link Sandbox#describe()} to compare against. Empty for {@link Edition#E2026_12_MINIMAL}.
     */
    Set<Option<?>> fromEdition() {
        return rules.editionOn();
    }

    // What options imply ({@link Option#implies}).

    /**
     * Whether the on/off option {@code w} is in force, with what implies it: off where an option it implies is set off
     * by hand (shortLivedLocals under preciseGc(false)); else as set; else as the edition has it; else on where an
     * option in force implies it (preciseGc under shortLivedLocals or a heapSize).
     */
    boolean inForce(Option<?> w) {
        Boolean known = inForce.get(w);
        if (known == null) {
            known = findInForce(w);
            inForce.put(w, known);
        }
        return known;
    }

    /** {@link #inForce}'s answers: each run asks, and an answer goes over every option for each it depends on. */
    private final Map<Option<?>, Boolean> inForce = new java.util.concurrent.ConcurrentHashMap<>();

    private boolean findInForce(Option<?> w) {
        for (Map.Entry<Option<?>, Object> e : w.implies().entrySet()) {
            if (e.getKey().onOff() && Boolean.FALSE.equals(rules.user(e.getKey()))) {
                return false;
            }
        }
        Object set = rules.user(w);
        if (set != null) {
            return (Boolean) set;
        }
        return fromEdition().contains(w) || implied(w);
    }

    /** Whether an option in force (an on/off one on, or one given a value) implies {@code w} on. */
    boolean implied(Option<?> w) {
        for (Option<?> x : Option.values()) {
            if (Boolean.TRUE.equals(x.implies().get(w)) && given(x)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code x} is in force: on, for an on/off option; given a value, for {@code heapSize}. */
    private boolean given(Option<?> x) {
        if (x == Option.HEAP_SIZE) {
            return machine.heap() > 0;
        }
        return x.onOff() && inForce(x);
    }

    /** What the machine is told, with what is implied: {@code gc(0)} under preciseGc, unless a gc is given. */
    MachineOptions machineInForce() {
        if (machine.gc() >= 0 || !inForce(Option.PRECISE_GC)) {
            return machine;
        }
        return machine.collecting((Double) Option.PRECISE_GC.implies().get(Option.GC));
    }

    /**
     * {@code base} as these settings rewrite it: as the rules say ({@link Rules#rewriteKey}), with the run's own
     * collector where preciseGc is in force, and locals short-lived where shortLivedLocals is.
     */
    nz.rd.determino.internal.sandbox.Rewriting rewriteKey(nz.rd.determino.internal.sandbox.Rewriting base) {
        return rules.rewriteKey(base).withCollected(inForce(Option.PRECISE_GC), inForce(Option.SHORT_LIVED_LOCALS));
    }

    // Budgets and settings the edition pins.

    /** How far back a stale read may go: as given, else as the edition pins it. */
    int historyDepth() {
        return (Integer) rules.run(Option.HISTORY_DEPTH);
    }

    /** Spin detection's limits: each as given, else as the edition pins it. */
    Engine.Loops loops() {
        return new Engine.Loops(
                (Integer) rules.run(Option.LOOP_DEPTH_LIMIT), (Integer) rules.run(Option.LOOP_CARRIED_LIMIT));
    }

    /** {@code Sandbox.dependencyOrdering}: the program-wide value, and per scope, as given. */
    Scoped<Boolean> dependencyOrdering() {
        return rules.scoped(Option.DEPENDENCY_ORDERING, true);
    }

    /** Whether dependency ordering is on where no scope names a class: as given, else as the edition has it. */
    boolean dependencyOrderingRoot() {
        Object root = rules.user(Option.DEPENDENCY_ORDERING);
        return root != null ? (Boolean) root : fromEdition().contains(Option.DEPENDENCY_ORDERING);
    }

    /** {@link #dependencyOrdering()}'s scopes as a table, for the machine. */
    ScopeTable memoryScopes() {
        return dependencyOrdering().table();
    }

    // For the engine.

    /** {@code map} and {@code key = value}, unmodifiable and sorted. */
    static Map<String, String> plus(Map<String, String> map, String key, String value) {
        Map<String, String> m = new TreeMap<>(map);
        m.put(Objects.requireNonNull(key), Objects.requireNonNull(value));
        return Collections.unmodifiableMap(m);
    }

    /** The engine's side of these settings over {@code config}: only what is set, so a caller's own config keeps the rest. */
    Config configure(Config config) {
        Config c = config;
        if (timeLimit != Engine.NEVER) {
            c = c.timeLimit(timeLimit);
        }
        if (stepLimit > 0) {
            c = c.stepLimit(stepLimit);
        }
        if (!loops().equals(Engine.Loops.DEFAULT)) {
            c = c.loops(loops());
        }
        if (on(Option.BUSY_TIME)) {
            c = c.busyTime(true);
        }
        if (!waitingIn.isEmpty()) {
            // A site is "Simple.method:line", by the class's simple name: each method as such a prefix.
            List<String> in = waitingIn.stream()
                    .map(m -> {
                        int hash = m.indexOf('#');
                        String simple = m.substring(m.lastIndexOf('.', hash) + 1, hash);
                        String name = m.substring(hash + 1);
                        return name.equals("*") ? simple + "." : simple + "." + name + ":";
                    })
                    .toList();
            c = c.spinWaits(op ->
                    op.site() != null && in.stream().anyMatch(m -> op.site().startsWith(m)));
        }
        return c;
    }

    /**
     * Settings being made: each setter sets one field and returns the builder; {@link #build} makes the immutable
     * {@link Settings}. Start from {@link Settings#defaults()}' builder or from {@link Settings#toBuilder()}.
     */
    static final class Builder {
        private Rules rules = Rules.NONE;
        private boolean editionChosen;
        private MachineOptions machine = MachineOptions.NONE;
        private long timeLimit = Engine.NEVER;
        private long stepLimit;
        private String faultThreads = ThreadNames.ALL;
        private String interruptThreads = ThreadNames.ALL;
        private List<String> waitingIn = List.of();
        private Map<String, String> properties = Map.of();
        private Map<String, String> env = Map.of();
        private Map<String, String> files = Map.of();
        private long writebackMillis = Long.MAX_VALUE;
        private Consumer<String> notes;
        private Recording recording;
        private boolean recordingLogs;
        private Order order;
        private Path snapshots;
        private Duration snapshotEvery;
        private RealIo realIo = RealIo.fromProperty();
        private int processors = MachineConfig.PROCESSORS;
        private Platform platform;
        private boolean modelYields;
        private int identityHashBits;
        private int carriers;
        private int virtualThreadJdk = 21;
        private ZoneId timeZone = ZoneId.of("UTC");
        private Locale locale = Locale.US;
        private LoopRules loopRules = LoopRules.NONE;

        Builder() {}

        private Builder(Settings s) {
            this.rules = s.rules;
            this.editionChosen = s.editionChosen;
            this.machine = s.machine;
            this.timeLimit = s.timeLimit;
            this.stepLimit = s.stepLimit;
            this.faultThreads = s.faultThreads;
            this.interruptThreads = s.interruptThreads;
            this.waitingIn = s.waitingIn;
            this.properties = s.properties;
            this.env = s.env;
            this.files = s.files;
            this.writebackMillis = s.writebackMillis;
            this.notes = s.notes;
            this.recording = s.recording;
            this.recordingLogs = s.recordingLogs;
            this.order = s.order;
            this.snapshots = s.snapshots;
            this.snapshotEvery = s.snapshotEvery;
            this.realIo = s.realIo;
            this.processors = s.processors;
            this.platform = s.platform;
            this.modelYields = s.modelYields;
            this.identityHashBits = s.identityHashBits;
            this.carriers = s.carriers;
            this.virtualThreadJdk = s.virtualThreadJdk;
            this.timeZone = s.timeZone;
            this.locale = s.locale;
            this.loopRules = s.loopRules;
        }

        Settings build() {
            return new Settings(this);
        }

        Builder rules(Rules rules) {
            this.rules = rules;
            return this;
        }

        /** The memory model, given (the USER layer's): it stays whatever edition is set. */
        Builder memoryModel(MemoryModel memoryModel) {
            this.rules = rules.model(memoryModel);
            this.modelYields = false;
            return this;
        }

        /** The platform's memory model, or the build's: in force unless a call gives one. */
        Builder yieldingModel(MemoryModel memoryModel) {
            if (modelYields || !rules.modelGiven()) {
                this.rules = rules.model(memoryModel);
                this.modelYields = true;
            }
            return this;
        }

        Builder edition(Edition edition) {
            this.rules = rules.edition(edition);
            return this;
        }

        Builder editionChosen(boolean editionChosen) {
            this.editionChosen = editionChosen;
            return this;
        }

        Builder machine(MachineOptions machine) {
            this.machine = machine;
            return this;
        }

        Builder timeLimit(long timeLimit) {
            this.timeLimit = timeLimit;
            return this;
        }

        Builder stepLimit(long stepLimit) {
            this.stepLimit = stepLimit;
            return this;
        }

        Builder faultThreads(String faultThreads) {
            this.faultThreads = faultThreads;
            return this;
        }

        Builder interruptThreads(String interruptThreads) {
            this.interruptThreads = interruptThreads;
            return this;
        }

        Builder waitingIn(List<String> waitingIn) {
            this.waitingIn = waitingIn;
            return this;
        }

        Builder properties(Map<String, String> properties) {
            this.properties = properties;
            return this;
        }

        Builder env(Map<String, String> env) {
            this.env = env;
            return this;
        }

        Builder files(Map<String, String> files) {
            this.files = files;
            return this;
        }

        Builder writebackMillis(long writebackMillis) {
            this.writebackMillis = writebackMillis;
            return this;
        }

        Builder notes(Consumer<String> notes) {
            this.notes = notes;
            return this;
        }

        Builder recording(Recording recording) {
            this.recording = recording;
            return this;
        }

        Builder recordingLogs(boolean recordingLogs) {
            this.recordingLogs = recordingLogs;
            return this;
        }

        Builder order(Order order) {
            this.order = order;
            return this;
        }

        Builder snapshots(Path snapshots) {
            this.snapshots = snapshots;
            return this;
        }

        Builder snapshotEvery(Duration snapshotEvery) {
            this.snapshotEvery = snapshotEvery;
            return this;
        }

        Builder realIo(RealIo realIo) {
            this.realIo = realIo;
            return this;
        }

        Builder identityHashBits(int bits) {
            this.identityHashBits = bits;
            return this;
        }

        Builder platform(Platform platform) {
            this.platform = platform;
            return this;
        }

        Builder processors(int processors) {
            this.processors = processors;
            return this;
        }

        Builder carriers(int carriers) {
            this.carriers = carriers;
            return this;
        }

        Builder virtualThreadJdk(int virtualThreadJdk) {
            this.virtualThreadJdk = virtualThreadJdk;
            return this;
        }

        Builder timeZone(ZoneId timeZone) {
            this.timeZone = timeZone;
            return this;
        }

        Builder locale(Locale locale) {
            this.locale = locale;
            return this;
        }

        Builder loopRules(LoopRules loopRules) {
            this.loopRules = loopRules;
            return this;
        }
    }
}
