package nz.rd.determino;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Explorer;
import nz.rd.determino.internal.sandbox.Disks;
import nz.rd.determino.internal.sandbox.Machine;
import nz.rd.determino.internal.sandbox.MachineConfig;
import nz.rd.determino.internal.sandbox.MachineOptions;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.internal.sandbox.Rewriting;
import nz.rd.determino.internal.sandbox.ScopedAnomaly;
import nz.rd.determino.internal.scope.Scope;
import nz.rd.determino.internal.scope.Scoped;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;

/**
 * The world a program runs in, and the options that change it: what a {@link Scenario} (one program) and a
 * {@link Cluster} (several nodes) share. Immutable: each option returns a changed copy, of the same kind, and leaves
 * this one as it was.
 *
 * <p>Options are named for the behaviour they set or add, as nouns: {@link #timeLimit}, {@link #processors},
 * {@link #hoistedReads}. Each that is on or off has {@code name(boolean)}, and {@code name()} for {@code name(true)}:
 * {@code loadBuffering(false)}, {@code shutdownHooks(false)}; one that takes a scope of classes also has
 * {@code name(scope)}, and {@code without(option, scope)} turns it off for a scope. One never set is as the edition
 * and the memory model have it. Each of these methods is a shorthand for the general form, which takes the option as a
 * value from {@link Option}, the table of them all: {@code with(Option.HOISTED_READS)}, {@code without(...)},
 * {@code with(Option.HOISTED_READS, "com.acme.**")} ({@link #with(Option, String, boolean)} says how scopes compose).
 * {@code strict*} is kept for failing rather than assuming something lenient
 * ({@link #strictJdk}, {@link #strictStalls}). A singular noun ({@link #property}, {@link #file}, {@link #probe}) adds
 * one more each call. The verbs are kept for what runs: {@code run}, {@code explore}, {@code replay}, {@code start}.
 *
 * <p>In a cluster every option applies to the whole run, so to every node: there is one memory model, one clock, one
 * network and one schedule. A system property, environment variable or file given here is every node's (each host's
 * disk has the file); {@link Cluster.Node} adds to them for one node.
 *
 * @param <S> {@link Scenario} or {@link Cluster}
 */
public abstract sealed class Sandbox<S extends Sandbox<S>> permits Scenario, Cluster {
    final Program program;
    final Settings settings;

    Sandbox(Program program, Settings settings) {
        this.program = program;
        this.settings = settings;
    }

    /** A copy of this, of its own kind, with these classes and settings as they are. */
    abstract S copy(Program program, Settings settings);

    /**
     * A copy of this, of its own kind, with these settings, and {@code program}'s classes rewritten as the settings'
     * rules say ({@link Rules#rewriteKey}): a new {@link Program} only where that differs.
     */
    final S with(Program program, Settings settings) {
        Rewriting r = settings.rewriteKey(program.rewriting);
        return copy(r.equals(program.rewriting) ? program : program.with(r), settings);
    }

    private S with(Settings settings) {
        return with(program, settings);
    }

    /** This, as its own kind. */
    @SuppressWarnings("unchecked")
    private S self() {
        return (S) this;
    }

    /** A copy whose classes are rewritten as {@code rewriting} says. */
    private S with(Rewriting rewriting) {
        return with(program.with(rewriting), settings);
    }

    final S withMachine(java.util.function.UnaryOperator<MachineOptions> change) {
        return with(settings.toBuilder().machine(change.apply(settings.machine)).build());
    }

    /** A copy with the on/off switch {@code w} set in the settings, and nothing else ({@link #with(Option, boolean)}). */
    final S withOption(Option<?> w, boolean on) {
        return with(settings.set(w, on));
    }

    /**
     * This, with the options {@code w} implies no longer set off by hand ({@link Option#implies}): of preciseGc(false)
     * then shortLivedLocals(), the later is in force.
     */
    final S implying(Option<?> w) {
        Settings t = settings;
        for (Option<?> o : w.implies().keySet()) {
            if (o.onOff() && Boolean.FALSE.equals(t.rules.user(o))) {
                t = t.unset(o);
            }
        }
        return t == settings ? self() : with(t);
    }

    // Options as values: what every option method below goes through.

    /** Turns {@code option} on: {@code with(Option.HOISTED_READS)} is {@code hoistedReads()}. */
    public S with(Option<?> option) {
        return with(option, true);
    }

    /** Turns {@code option} off: {@code without(Option.HOISTED_READS)} is {@code hoistedReads(false)}. */
    public S without(Option<?> option) {
        return with(option, false);
    }

    /**
     * Turns {@code option}, an on/off switch ({@link Option#onOff()}) or a setting per scope ({@link Option#scoped()}),
     * on or off: {@code with(Option.HOISTED_READS, false)} is {@code hoistedReads(false)}. For a setting per scope, the
     * value is for every class no scope names. An option that takes a value ({@link #stepLimit}) is refused: use its
     * own method, or {@link Option#set(Sandbox, String)} with its text.
     */
    public S with(Option<?> option, boolean on) {
        if (option.rooted()) {
            return withRooted(option, scopedValue(option).root(on));
        }
        if (option == Option.INTERRUPTS) {
            return interruptsEverywhere(on);
        }
        if (!option.onOff()) {
            throw new IllegalArgumentException(option + " takes a value, not on or off");
        }
        S s = withOption(option, on);
        return on ? s.implying(option) : s;
    }

    /**
     * Gives {@code option} {@code value} for the run, typed: {@code with(Option.PROCESSORS, 4)} is
     * {@code processors(4)}, {@code with(Option.HOISTED_READS, false)} is {@code hoistedReads(false)}.
     */
    public <T> S with(Option<T> option, T value) {
        return option.setValue(self(), value);
    }

    /**
     * Gives {@code option} {@code value} for the classes {@code scope} names, typed: one of a class's treatment's
     * options ({@code with(Option.CONCURRENT_USE, "com.acme.Foo", ConcurrentUse.EXPLORED)}, see {@link #treat}), or
     * an on/off setting per scope ({@link #with(Option, String, boolean)}).
     */
    public <T> S with(Option<T> option, String scope, T value) {
        if (option.valuePerScope()) {
            return withRule(option, java.util.Objects.requireNonNull(scope, "scope"), value);
        }
        if (!(value instanceof Boolean on)) {
            throw new IllegalArgumentException(option + " takes no value per scope");
        }
        return with(option, scope, on.booleanValue());
    }

    /** Turns {@code option} off for the classes {@code scope} names ({@link #with(Option, String, boolean)}). */
    public S without(Option<?> option, String scope) {
        return with(option, scope, false);
    }

    /**
     * Turns {@code option}, a setting per scope ({@link Option#scoped()}), on or off for the classes {@code scope}
     * names, whatever it is for the rest: {@code with(Option.HOISTED_READS, "com.acme.**", true)} is
     * {@code hoistedReads("com.acme.**")}, and {@code false} is {@link #without(Option, String)}.
     *
     * <p>A scope is {@code "pkg.Class"} (a class and its nested classes), {@code "pkg.*"} (a package) or
     * {@code "pkg.**"} (a package and its subpackages); a JDK class brought inside is named by its own name. Each
     * option says what a scope is matched against ({@link Option#matched()}): the code that makes the access
     * for most, the class that declares the field for {@link #memoryModel(String, MemoryModel)}, the class of the object read
     * through for {@link #dependencyOrdering}. Every scoped setting composes the same way: the scope that names a class
     * most closely wins; of two that name it as closely, the one given later; where no scope names it, the value of
     * {@link #with(Option, boolean)}, or as the edition has it. That program-wide value is for every class inside,
     * the program's own and the JDK's brought inside alike (not those inside only so that their hashes replay); the
     * JDK's classes inside have one built-in scope, for {@link #dependencyOrdering}, which they are written for.
     * Giving a scope again replaces its value. So
     * {@code hoistedReads().without(Option.HOISTED_READS, "org.lib.**")} leaves a library out, and
     * {@code hoistedReads(false).hoistedReads("com.acme.**")} keeps it to the code under test.
     */
    public S with(Option<?> option, String scope, boolean on) {
        if (!option.scoped()) {
            throw new IllegalArgumentException(option + " takes no scope");
        }
        Scope.classes(scope, option.text(), option.matched().described());
        if (option.rooted()) {
            return withRooted(option, scopedValue(option).with(scope, on));
        }
        return with(settings.scoped(option, scope.trim(), on));
    }

    /**
     * Puts {@code option} back as if never set: an on/off option as the edition and the memory model have it; a
     * setting per scope with neither its program-wide value nor any scope, where {@code with(option, false)} would set
     * the program-wide value only and keep the scopes. Refused for an option with a value ({@link #stepLimit}): set
     * that to its default.
     */
    public S reset(Option<?> option) {
        if (option.valuePerScope()) {
            return with(settings.toBuilder().rules(settings.rules.reset(option)).build());
        }
        if (option.rooted()) {
            return withRooted(option, Scoped.none());
        }
        if (!option.onOff() || option.phase() != Option.Phase.RUN) {
            throw new IllegalArgumentException("reset(" + option + "): only an on/off option kept with the settings,"
                    + " or a setting per scope; set " + option + " as its own method does");
        }
        return with(settings.unset(option).unscoped(option));
    }

    /**
     * Treats the classes each of {@code scopes} names as {@code treatment} says: its four options
     * ({@link Option#STATE}, {@link Option#STEPS}, {@link Option#ORDERING}, {@link Option#CONCURRENT_USE}) given for
     * those classes. A scope is {@code "pkg.Class"} (a class and its nested classes), {@code "pkg.*"} or
     * {@code "pkg.**"}. The closest scope that names a class wins; of two that name it as closely, the one given later.
     * Classes no scope names are {@link Treatment#UNDER_TEST}.
     *
     * <pre>{@code
     * // Explore only the cache; run the rest of the service as atomic, fenced calls.
     * s.treat(Treatment.THREAD_SAFE, "com.acme.**").treat(Treatment.UNDER_TEST, "com.acme.cache.**")
     * }</pre>
     *
     * <p>The JDK's classes are named the same way, by their own names, and the same call brings them inside:
     * {@code treat(Treatment.UNDER_TEST, "java.util.concurrent.*", "java.util.concurrent.locks.*")} loads each as an
     * instrumented copy of the JDK's class file, its fields locations and its locks, parks and compare-and-sets steps,
     * as the program's own code. So {@code java.util}'s collections that aren't thread-safe ({@code "java.util.HashMap"},
     * {@code "java.util.ArrayList"}) lose an add under a race, as on a JVM, where by default each call is one step and
     * a race ends the run {@code CONCURRENT_USE}; and {@code "java.lang.StringBuilder"},
     * {@code "java.lang.AbstractStringBuilder"} and {@code "java.text.SimpleDateFormat"} lose an append or mix up a
     * date. A JDK method that takes or returns such a class by name, not by an interface ({@code Collections.list},
     * {@code Matcher.appendReplacement(StringBuilder, ...)}), can't be given the sandbox's: the run ends there,
     * {@code UNSUPPORTED}, naming it. Each costs steps. {@code "java.util.*"} is the collections and the other classes of
     * java.util with state that threads may share, and {@code "java.util.**"} java.util.concurrent and its packages too: not
     * its interfaces, streams, dates, locales and the like. A JDK class the run doesn't copy can take no other treatment.
     *
     * <p>A class treated other than UNDER_TEST is no longer explored inside: what a run finds there is only as good as
     * the claim. A class named exactly that can't take a value is refused before the run (a program class can't be
     * {@link Treatment#STATELESS}), and so is a package given as a class ({@code "com.acme"}, for {@code "com.acme.**"});
     * a class that isn't on the class path is warned of, once, on standard error. A pattern applies where it can. The
     * scenario's entry class must stay UNDER_TEST.
     */
    public S treat(Treatment treatment, String... scopes) {
        java.util.Objects.requireNonNull(treatment, "treatment");
        if (scopes.length == 0) {
            throw new IllegalArgumentException(
                    "treat(" + treatment.name() + "): give the classes, as one or more scopes");
        }
        S s = self();
        for (String scope : scopes) {
            s = s.withRule(Option.STATE, scope, treatment.state())
                    .withRule(Option.STEPS, scope, treatment.steps())
                    .withRule(Option.ORDERING, scope, treatment.ordering())
                    .withRule(Option.CONCURRENT_USE, scope, treatment.concurrentUse());
        }
        return s;
    }

    /**
     * A copy with {@code option} {@code value} in the USER layer, for the classes {@code scope} names (checked as a
     * scope of classes), or for the run (null): one of a class's treatment's options.
     */
    final S withRule(Option<?> option, String scope, Object value) {
        java.util.Objects.requireNonNull(value, option.text());
        if (!option.valuePerScope()) {
            throw new IllegalArgumentException(option + " takes no value per scope");
        }
        if (scope != null) {
            Scope.classes(scope, option.text(), option.matched().described());
        }
        return with(settings.toBuilder()
                .rules(settings.rules.with(option, scope, value))
                .build());
    }

    /** A setting per scope kept as one value ({@link Option#rooted()}), as given. */
    private Scoped<Boolean> scopedValue(Option<?> option) {
        return settings.rules.scoped(option, true);
    }

    /** {@code rules} with {@code value}'s root and scopes given to {@code option}, in order. */
    private static Rules rules(Rules rules, Option<?> option, Scoped<Boolean> value) {
        Rules r = value.root() == null ? rules : rules.with(option, null, value.root());
        for (Scoped.Entry<Boolean> e : value.entries()) {
            r = r.with(option, e.scope(), e.value());
        }
        return r;
    }

    /** A copy with a setting per scope kept as one value ({@link Option#rooted()}) replaced. */
    private S withRooted(Option<?> option, Scoped<Boolean> value) {
        return with(settings.toBuilder()
                .rules(rules(settings.rules.reset(option), option, value))
                .build());
    }

    // The memory model.

    /**
     * Runs under another memory model. Never set, the model is the one the edition names
     * ({@link Edition#defaultModel()}), or a {@link #platform}'s; once set it stays, whatever edition or platform is set
     * later. Shares the rewritten
     * classes. The options that need a particular model ({@link #loadBuffering}, {@link #incoherentPlainReads}) are
     * checked against the one in force when it runs.
     */
    public S memoryModel(MemoryModel model) {
        java.util.Objects.requireNonNull(model);
        return with(settings.toBuilder().memoryModel(model).build());
    }

    /**
     * Models this edition: the options their table has on under the memory model are on by default, their
     * depths ({@link #historyDepth}, {@link #loopDepthLimit}, {@link #loopCarriedLimit}) are those it pins, and the
     * memory model, if none was given, is its default model. Every option is worked out the same way, whatever the
     * order of the calls: as set by its own method if it is; else as the edition has it under the model, unless
     * what was set makes it refused (a part of the compiler layer, with the layer set off). Set on by its own method
     * where the model refuses it, it is refused as ever. Of two calls, the last is in force.
     */
    public S edition(Edition edition) {
        return edition(edition, true);
    }

    /** {@link #edition(Edition)}; {@code chosen}: by a call or the build's property, not a factory's fallback to {@link Edition#LATEST}. */
    final S edition(Edition edition, boolean chosen) {
        java.util.Objects.requireNonNull(edition);
        // What the edition turns on, kept with the program (the collector's, the JDK classes it brings inside), follows
        // the rules as they are ({@link Settings#rewriteKey}).
        return with(settings.toBuilder().edition(edition).editionChosen(chosen).build());
    }

    /**
     * Under a test's own JDK table in place of the edition's ({@code EditionTest}): an edition that differs from a dated
     * one only in its table. Not API.
     */
    final S jdkTable(nz.rd.determino.internal.sandbox.JdkTable table) {
        return with(settings.toBuilder().rules(settings.rules.jdkTable(table)).build());
    }

    /**
     * Takes the build's choices: the edition {@code -Ddetermino.edition} names, else {@link Edition#LATEST}
     * (then not counted as chosen: the run says so once, or is refused under {@code -Ddetermino.edition=required}, see {@link #check}), and the memory model
     * {@code -Ddetermino.memoryModel} names, if any. What every factory starts from.
     */
    final S fromBuild() {
        Edition a = Edition.fromProperty();
        S s = edition(a != null ? a : Edition.LATEST, a != null);
        String platform = nz.rd.determino.internal.engine.SystemProperties.text(Platform.PROPERTY);
        if (platform != null) {
            s = s.platform(Platform.named(platform));
        }
        MemoryModel m = MemoryModel.fromProperty();
        return m == null
                ? s
                : with(s.settings.toBuilder().yieldingModel(m).build()); // Over the build's platform, under a call's.
    }

    /**
     * Lets {@code System.arraycopy} between two arrays, or within one where the ranges don't overlap, copy its
     * elements in either order, a choice per call: the JVM's copy stubs go in chunks, tails first or backward, so a
     * racing reader may see the end of a copy before its start. Each element is still copied whole. A reader that
     * assumes it sees a prefix of a copy breaks under it. <b>Experimental.</b> Overlapping copies keep the order that
     * makes them right.
     *
     * <p>Cost: a choice per copy of two elements or more.
     */
    public S bulkCopyOrder() {
        return with(Option.BULK_COPY_ORDER);
    }

    /** Turns {@link #bulkCopyOrder()} on or off; off by default. */
    public S bulkCopyOrder(boolean on) {
        return with(Option.BULK_COPY_ORDER, on);
    }

    /**
     * Gives identity hashes ({@code System.identityHashCode}, {@code Object.hashCode} not overridden) only
     * {@code bits} bits, so that distinct objects share them often: {@code 2} gives four values. They are never
     * unique on a real JVM (31 bits on 64-bit HotSpot, fewer with compact object headers), and code that orders locks
     * by them without a tie-breaker, or uses them as ids, breaks rarely and badly. <b>Experimental.</b> Which objects
     * collide follows {@link #hashSalt}.
     *
     * <p>Cost: none in steps; outcomes that need a collision show only under it.
     */
    public S identityHashBits(int bits) {
        if (bits < 1 || bits > 31) {
            throw new IllegalArgumentException("identityHashBits: 1 to 31, not " + bits);
        }
        return with(settings.toBuilder().identityHashBits(bits).build());
    }

    /**
     * Runs as if on {@code platform}: its operating system and CPU names, JVM names, byte order and unaligned access,
     * as the program probes them, and its CPU's memory model, over the edition's and under one given by
     * {@link #memoryModel}, before or after. <b>Experimental.</b>
     * For a whole build, {@code -Ddetermino.platform=aix-ppc64-openj9} ({@link Platform#named}), under the memory
     * model's property.
     *
     * <p>Cost: none. It changes which code paths a library takes, so the runs may differ entirely.
     */
    public S platform(Platform platform) {
        java.util.Objects.requireNonNull(platform);
        return with(settings.toBuilder()
                .platform(platform)
                .yieldingModel(platform.memoryModel())
                .build());
    }

    /**
     * Lets a plain read of a field return a value that another thread's store writes later (load buffering: LB's
     * {@code 1 1}). The value is one that some store of the program writes to the field and hasn't written yet, and the
     * read keeps it only if another thread then writes it, by a write that doesn't derive from the read: the constants
     * stores write, folded where computed from constants alone; a value computed from another read is never promised. A
     * run where no such write comes is discarded ({@code PRUNED}).
     *
     * <p>Under {@link MemoryModel#JMM}, {@link MemoryModel#ARM64}, {@link MemoryModel#ARM32}, and
     * {@link MemoryModel#X86_64} with {@link #compilerReorderings}; refused under the others. The typical and maximal
     * editions ({@link Edition#E2026_12_TYPICAL}) have it on, as C2 schedules a plain load after later stores that
     * don't depend on it (LB's {@code 1 1} is HotSpot's on x86_64 too); turn it off there for a cheaper search. Per scope,
     * it goes by the code that makes the read, not the writer's.
     *
     * <p>Cost: every such read is one more choice, so searches are larger (LB under ARM64 at bound 2: 322 runs off, 638 on).
     */
    public S loadBuffering() {
        return with(Option.LOAD_BUFFERING);
    }

    /** Turns {@link #loadBuffering()} on or off for every class no scope names; as the edition has it. */
    public S loadBuffering(boolean on) {
        return with(Option.LOAD_BUFFERING, on);
    }

    /**
     * Turns {@link #loadBuffering()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S loadBuffering(String scope) {
        return with(Option.LOAD_BUFFERING, scope, true);
    }

    /**
     * Lets a plain field load be read at its value's first use rather than where it is made (pending loads, a prototype),
     * so it can see a write made after the thread's own later stores. That is load buffering of any value, computed ones
     * included ({@code LB_computed} with its read kept in a local), with no value guessed: every read returns a value some
     * thread wrote, so nothing comes out of thin air. Leaving a load pending is a choice. A pending load is read early,
     * where it is, at a call, a branch or join, any access that isn't plain, an access to a field of the same name, or an
     * exception handler's range; one is pending at a time per thread. Only instance and static fields, never array
     * elements.
     *
     * <p>Under {@link MemoryModel#JMM}, the ARM models, and {@link MemoryModel#X86_64} with
     * {@link #compilerReorderings}; refused under the others. Per scope, it goes by the code that makes the load, so that
     * the extra choices go to the code under test.
     *
     * <p>Cost: one more choice at each such load; the program's classes are rewritten again.
     */
    public S pendingLoads() {
        return with(Option.PENDING_LOADS);
    }

    /** Turns {@link #pendingLoads()} on or off for every class no scope names; off by default. */
    public S pendingLoads(boolean on) {
        return with(Option.PENDING_LOADS, on);
    }

    /**
     * Turns {@link #pendingLoads()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S pendingLoads(String scope) {
        return with(Option.PENDING_LOADS, scope, true);
    }

    /**
     * Lets a thread's plain reads of one location go backwards under the Java memory model. The JMM's letter allows it
     * (it promises coherence only to volatile, opaque and acquire accesses); no JVM does it. Opaque reads
     * ({@code getOpaque}) stay coherent.
     *
     * <p>Use it to check code against the letter of the JMM. Only under {@link MemoryModel#JMM}; refused under the
     * others.
     */
    public S incoherentPlainReads() {
        return with(Option.INCOHERENT_PLAIN_READS);
    }

    /** Turns {@link #incoherentPlainReads()} on or off; off by default. */
    public S incoherentPlainReads(boolean on) {
        return with(Option.INCOHERENT_PLAIN_READS, on);
    }

    /**
     * Lets a plain read in a loop be hoisted out of it, as a JIT compiles it: a thread that has read a field at a place
     * keeps that value there for good (a choice, made once, the first time a newer write could be seen). This is how a
     * plain stop flag never stops a compiled loop. Opaque, acquire and volatile reads are never hoisted, nor a read past
     * the thread's own store to the field (a register copy is stored to as well).
     *
     * <p>Under any memory model. A part of {@link #compilerReorderings}, on wherever it is unless set off. Per scope, it
     * goes by the code that makes the read (a loop that reads through another class's getter is that class's read).
     */
    public S hoistedReads() {
        return with(Option.HOISTED_READS);
    }

    /**
     * Turns {@link #hoistedReads()} on or off for every class no scope names; on wherever {@link #compilerReorderings} is, unless set.
     */
    public S hoistedReads(boolean on) {
        return with(Option.HOISTED_READS, on);
    }

    /**
     * Turns {@link #hoistedReads()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S hoistedReads(String scope) {
        return with(Option.HOISTED_READS, scope, true);
    }

    /**
     * Adds the reorderings HotSpot's C2 compiler makes: the compiler layer. Its parts are each on with it unless set off,
     * and each but {@link #hoistedReads} is refused on without it:
     * <ul>
     *   <li>{@link #hoistedReads};</li>
     *   <li>{@link #storeScheduling}: under {@link MemoryModel#X86_64}, a thread's plain stores may reach memory out of
     *       program order (a choice at each), ahead of its earlier plain stores to other locations;</li>
     *   <li>{@link #loadScheduling}: under {@link MemoryModel#X86_64}, its plain loads may return what memory held at any
     *       time back to its last compiler barrier, after the load that gave the reference they read through, and no
     *       earlier than a write the thread has seen there through the same reference, or made; under
     *       {@link MemoryModel#ARM64}, two loads of one field through references C2 can't prove the same may go either
     *       way round;</li>
     *   <li>{@link #lockElision}: under any model, a lock on a {@code new Object()} that never escapes its method is
     *       elided (escape analysis);</li>
     *   <li>{@link #lockCoarsening}: a {@code synchronized} block followed by another on the same {@code this} or
     *       parameter, with no call or volatile access between them, may be coarsened into one (a choice).</li>
     * </ul>
     * A compiler barrier is a volatile, acquire, release or opaque access, a read-modify-write, a fence, a monitor, a call
     * the compiler can't see into, or the end of a constructor that wrote a final (stores only). So message passing on
     * plain fields fails ({@code 1 0}) on x86, as do IRIW and an object published by a plain store. Stores aren't sunk out
     * of loops; docs/internals.md lists where the models are stricter than the real thing.
     *
     * <p>The typical and maximal editions ({@link Edition#E2026_12_TYPICAL}) turn it on, and are the recommended way to
     * use it; this adds the layer to a model by hand. The JMM and the ARM models reorder plain accesses already;
     * under {@link MemoryModel#SEQUENTIAL} it is refused. Per scope, it goes by the code that makes the access, takes the
     * lock or makes the read, and the layer's parts apply only where the layer does.
     */
    public S compilerReorderings() {
        return with(Option.COMPILER_REORDERINGS);
    }

    /** Turns {@link #compilerReorderings()} on or off for every class no scope names; as the edition has it. */
    public S compilerReorderings(boolean on) {
        return with(Option.COMPILER_REORDERINGS, on);
    }

    /**
     * Turns {@link #compilerReorderings()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S compilerReorderings(String scope) {
        return with(Option.COMPILER_REORDERINGS, scope, true);
    }

    /**
     * Lets a thread's plain stores reach memory out of program order under {@link MemoryModel#X86_64}, as C2 schedules
     * them: a store may go ahead of the thread's earlier plain stores to other locations (a choice at each).
     *
     * <p>A part of {@link #compilerReorderings}: on wherever it is unless set off, and refused on without it. Only under
     * {@link MemoryModel#X86_64}, where the model itself keeps stores in order. Per scope, it goes by the code that makes
     * the store.
     */
    public S storeScheduling() {
        return with(Option.STORE_SCHEDULING);
    }

    /**
     * Turns {@link #storeScheduling()} on or off for every class no scope names; on wherever {@link #compilerReorderings} is, unless set.
     */
    public S storeScheduling(boolean on) {
        return with(Option.STORE_SCHEDULING, on);
    }

    /**
     * Turns {@link #storeScheduling()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S storeScheduling(String scope) {
        return with(Option.STORE_SCHEDULING, scope, true);
    }

    /**
     * Lets a thread's plain loads be made early, as C2 schedules them: under {@link MemoryModel#X86_64}, a load may return
     * what memory held at any time back to the thread's last compiler barrier; under {@link MemoryModel#ARM64}, two loads
     * of one field through references C2 can't prove the same may go either way round.
     *
     * <p>A part of {@link #compilerReorderings}: on wherever it is unless set off, and refused on without it. Only under
     * {@link MemoryModel#X86_64} and {@link MemoryModel#ARM64}. Per scope, it goes by the code that makes the load.
     */
    public S loadScheduling() {
        return with(Option.LOAD_SCHEDULING);
    }

    /**
     * Turns {@link #loadScheduling()} on or off for every class no scope names; on wherever {@link #compilerReorderings} is, unless set.
     */
    public S loadScheduling(boolean on) {
        return with(Option.LOAD_SCHEDULING, on);
    }

    /**
     * Turns {@link #loadScheduling()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S loadScheduling(String scope) {
        return with(Option.LOAD_SCHEDULING, scope, true);
    }

    /**
     * Elides a lock on a {@code new Object()} that never escapes its method, as C2's escape analysis does, so the block
     * orders nothing.
     *
     * <p>A part of {@link #compilerReorderings}: on wherever it is unless set off, and refused on without it. Under any
     * model the layer is accepted under. Per scope, it goes by the code that holds the {@code synchronized} block.
     */
    public S lockElision() {
        return with(Option.LOCK_ELISION);
    }

    /**
     * Turns {@link #lockElision()} on or off for every class no scope names; on wherever {@link #compilerReorderings} is, unless set.
     */
    public S lockElision(boolean on) {
        return with(Option.LOCK_ELISION, on);
    }

    /** Turns {@link #lockElision()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}). */
    public S lockElision(String scope) {
        return with(Option.LOCK_ELISION, scope, true);
    }

    /**
     * Lets a {@code synchronized} block followed by another on the same {@code this} or parameter, with no call or
     * volatile access between them, be coarsened into one, as C2 does (a choice), so another thread can't get in between.
     *
     * <p>A part of {@link #compilerReorderings}: on wherever it is unless set off, and refused on without it. Per scope, it
     * goes by the code that holds the {@code synchronized} blocks.
     */
    public S lockCoarsening() {
        return with(Option.LOCK_COARSENING);
    }

    /**
     * Turns {@link #lockCoarsening()} on or off for every class no scope names; on wherever {@link #compilerReorderings} is, unless set.
     */
    public S lockCoarsening(boolean on) {
        return with(Option.LOCK_COARSENING, on);
    }

    /**
     * Turns {@link #lockCoarsening()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S lockCoarsening(String scope) {
        return with(Option.LOCK_COARSENING, scope, true);
    }

    /**
     * Splits each plain, non-volatile {@code long} or {@code double} field or array element access into two 32-bit halves,
     * as a 32-bit JVM does and JLS 17.7 allows. Each half is its own step, in either order (a choice), so a read may see a
     * write half made, or combine halves of two writes. Volatile, opaque and stronger accesses ({@code VarHandle} modes,
     * the atomics) stay whole.
     *
     * <p>For libraries that must run on 32-bit JVMs (OpenJDK's ARM32 port; 32-bit x86 in older JDKs); 64-bit HotSpot never
     * tears. Under {@link MemoryModel#SEQUENTIAL}, {@link MemoryModel#JMM} or {@link MemoryModel#ARM32} (OpenJDK's 32-bit
     * ARM port's ordering, ARMv7's); refused under {@link MemoryModel#X86_64}, whose 32-bit JVMs are gone from current
     * JDKs, and under {@link MemoryModel#ARM64}, which models AArch64, where no JVM tears.
     */
    public S wordTearing() {
        return with(Option.WORD_TEARING);
    }

    /** Turns {@link #wordTearing()} on or off; by default as the {@link Edition} has it. */
    public S wordTearing(boolean on) {
        return with(Option.WORD_TEARING, on);
    }

    /**
     * Splits an unaligned {@code Unsafe} access to a primitive array into one step per element, lowest address first, so
     * another thread may see it part made. It applies to a plain, opaque, ordered or volatile access that covers several
     * elements and isn't aligned to its own width ({@code getLong} at an odd offset of a {@code byte[]}). An aligned
     * access, and any compare-and-set or get-and-update, stays whole.
     *
     * <p>On x86 such an access is atomic within a cache line and not across one, and an array's offset doesn't say which;
     * by default it is one step under {@link MemoryModel#SEQUENTIAL} and {@link MemoryModel#X86_64}. The JMM and the ARM
     * models read and write each element through the model anyway.
     */
    public S unalignedTearing() {
        return with(Option.UNALIGNED_TEARING);
    }

    /** Turns {@link #unalignedTearing()} on or off; by default as the {@link Edition} has it. */
    public S unalignedTearing(boolean on) {
        return with(Option.UNALIGNED_TEARING, on);
    }

    /**
     * Lets a weak compare-and-set of an atomic left outside fail though the value is as expected, as the JDK allows (a
     * choice at each).
     *
     * <p>Use it to check retry loops around {@code weakCompareAndSet}. Per scope, it goes by the code that calls the
     * compare-and-set; an access through {@code Unsafe} is not attributed to a class, and is as for the whole program.
     */
    public S spuriousCasFailures() {
        return with(Option.SPURIOUS_CAS_FAILURES);
    }

    /** Turns {@link #spuriousCasFailures()} on or off for every class no scope names; by default as the {@link Edition} has it. */
    public S spuriousCasFailures(boolean on) {
        return with(Option.SPURIOUS_CAS_FAILURES, on);
    }

    /**
     * Turns {@link #spuriousCasFailures()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S spuriousCasFailures(String scope) {
        return with(Option.SPURIOUS_CAS_FAILURES, scope, true);
    }

    // Settings per scope.

    /**
     * Orders reads through a reference after the read that gave it, under the Java memory model: a read of an object's
     * fields or elements sees at least what the write that published the reference had seen. Every JVM gives this; the
     * letter of the JMM doesn't promise it.
     *
     * <p>Only under {@link MemoryModel#JMM}; the other models order dependencies anyway, and refuse it. The JDK's classes
     * brought inside are dependency-ordered already, as they are written for it. Per scope, it goes by the class of the
     * object read through (an array by its element class): on for a library written for dependency ordering
     * ({@code "org.jctools.**"}), so that the rest of the program is still held to the letter; off
     * ({@code "java.util.concurrent.*"}) to hold the JDK's classes inside to the letter too.
     *
     * <p>Cost: none; it leaves out outcomes, so runs are fewer.
     */
    public S dependencyOrdering() {
        return with(Option.DEPENDENCY_ORDERING);
    }

    /** Turns {@link #dependencyOrdering()} on or off for every class no scope names; by default as the {@link Edition} has it. */
    public S dependencyOrdering(boolean on) {
        return with(Option.DEPENDENCY_ORDERING, on);
    }

    /**
     * Turns {@link #dependencyOrdering()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S dependencyOrdering(String scope) {
        return with(Option.DEPENDENCY_ORDERING, scope, true);
    }

    /**
     * Gives the fields the classes {@code scope} names declare the memory model {@code model}: under
     * {@link MemoryModel#SEQUENTIAL}, every read and write of such a non-final field is as if the field were
     * {@code volatile}, under every model of the run: those fields then have no stale reads, no reordered writes and no
     * hoisted loads, and a write to one publishes what its thread wrote before. Array elements, and accesses through
     * reflection, {@code Unsafe} or a {@code VarHandle}, keep their own modes. A scope may only make fields stronger, as
     * the machine runs one model: {@code model} is SEQUENTIAL, or the run's model ({@link #memoryModel(MemoryModel)}),
     * which undoes a wider scope: {@code memoryModel("org.lib.**", SEQUENTIAL).memoryModel("org.lib.Racy", JMM)}
     * under JMM. {@code "**"} names every class. A class named exactly must be stepped inside ({@code steps=INSIDE}:
     * {@link Treatment#UNDER_TEST}), or the run is refused; a pattern applies to the classes it names that are.
     *
     * <p>For code that isn't under test, so that a weak model's departures, and the search's runs, go to the code
     * that is. It hides bugs where it applies, and can hide some elsewhere that its fields would publish. It goes by
     * the class that declares the field.
     *
     * <p>Cost: none in runs (fewer: its fields have no departures); the program's classes are rewritten again.
     */
    public S memoryModel(String scope, MemoryModel model) {
        return withRule(
                Option.MEMORY_MODEL,
                java.util.Objects.requireNonNull(scope, "scope"),
                java.util.Objects.requireNonNull(model, "model"));
    }

    /**
     * Runs array loads and stores as the JVM's own, with no step and no memory model, so they always see memory as it is
     * and nothing interleaves inside them.
     *
     * <p>The cheapest way to run code whose arrays don't matter to the question (by scope): its arrays then cost no steps,
     * and a search spends its runs elsewhere. Only for arrays that other code doesn't also write while this code reads
     * them: under {@link MemoryModel#X86_64}, a store still in its thread's buffer isn't seen by an unstepped load, even
     * the thread's own. Per scope, it goes by the class of the code that does the access, not the array's.
     *
     * <p>Cost: fewer steps and runs; the program's classes are rewritten again.
     */
    public S unsteppedArrays() {
        return with(Option.UNSTEPPED_ARRAYS);
    }

    /** Turns {@link #unsteppedArrays()} on or off for every class stepped inside that no scope names; off by default. */
    public S unsteppedArrays(boolean on) {
        return with(Option.UNSTEPPED_ARRAYS, on);
    }

    /**
     * Turns {@link #unsteppedArrays()} on for the classes {@code scope} names ({@link #with(Option, String, boolean)}).
     */
    public S unsteppedArrays(String scope) {
        return with(Option.UNSTEPPED_ARRAYS, scope, true);
    }

    /**
     * Lets a read go back over at most {@code writes} of its location's latest writes (a stale read),
     * and a write be placed before at most that many (2+2W: coherence order far from the order of execution), under
     * {@link MemoryModel#JMM} and the ARM models; 32 if never set, from 1 to 1024. A fidelity setting, not a budget:
     * shallower leaves outcomes out (and costs fewer runs), deeper finds more (each such access has up to that many
     * choices). For the whole run: a location's history has no class a scope could name (an array element's has none
     * at all); to keep a library's fields from going stale, use {@link #memoryModel(String, MemoryModel)} with SEQUENTIAL. The other
     * models refuse it.
     */
    public S historyDepth(int writes) {
        if (writes < 1 || writes > 1024) {
            throw new IllegalArgumentException("historyDepth(" + writes + "): from 1 to 1024 writes");
        }
        return with(settings.toBuilder()
                .rules(settings.rules.with(Option.HISTORY_DEPTH, null, writes))
                .build());
    }

    // The JDK.

    /**
     * Ends the run {@code UNSUPPORTED}, naming the call, at a call into a JDK class whose memory effects determino hasn't
     * reviewed. By default such a call counts as a full fence, which may hide a bug but never invents one.
     *
     * <p>Use it to see which parts of the JDK a program relies on.
     */
    public S strictJdk() {
        return with(Option.STRICT_JDK);
    }

    /** Turns {@link #strictJdk()} on or off; off by default. */
    public S strictJdk(boolean on) {
        return with(Option.STRICT_JDK, on);
    }

    /**
     * Makes {@code Runtime.availableProcessors()} return {@code n}, both in the program and in the JDK code that runs
     * inside the sandbox ({@link #treat}). Code that sizes itself by the processor count therefore sees
     * {@code n} too. The count is the scenario's, so a run replays on any host. The host's own count is not visible
     * to the program or to JDK code brought inside; JDK classes that are not brought inside still see it.
     *
     * <p>Default 3, the least that gives the common {@code ForkJoinPool} two workers, so that two of its tasks can race. Change it to check code that behaves differently with one processor or with many, or that
     * sizes a pool from the processor count. {@code n} must be at least 1.
     *
     * <p>Examples, with the JDK classes brought inside ({@code treat(Treatment.UNDER_TEST, "java.util.concurrent.*")}): the common
     * {@code ForkJoinPool}'s parallelism is {@code n - 1}, and with it whether {@code CompletableFuture}'s
     * {@code *Async} methods use that pool (they do from 3 processors); {@code ConcurrentHashMap}'s and
     * {@code LongAdder}'s spreading follows {@code n}.
     *
     * <p>It also sets how many carrier threads virtual threads use, unless {@link #virtualThreads} gives a number.
     */
    public S processors(int n) {
        if (n < 1) {
            throw new IllegalArgumentException("processors: at least 1, not " + n);
        }
        return with(settings.toBuilder().processors(n).build());
    }

    /**
     * Runs virtual threads ({@code Thread.ofVirtual()}, {@code Executors.newVirtualThreadPerTaskExecutor()}) on
     * {@code carriers} carrier threads, with the pinning rules of JDK {@code jdk}. A virtual thread runs only while it
     * is mounted on a carrier, and is never taken off one while it runs. When it parks, sleeps or joins, it gives its
     * carrier up and needs a free one to go on. A virtual thread blocked in I/O counts as having given its carrier up,
     * though it doesn't wait for one to go on.
     * With {@code jdk} below 24 (JDK 21 rules), a virtual thread that blocks while it holds a monitor, or while it
     * waits to enter one, keeps its carrier: it is pinned. ({@code Object.wait} does not pin: on JDK 21 it does, but
     * the scheduler adds a carrier for the while, so it is as if it gave its own up.) If every carrier is pinned, the
     * virtual threads waiting for a carrier can't run, and a run that needs them ends {@code DEADLOCK}. With
     * {@code jdk} 24 or later (JEP 491), such a virtual thread gives its carrier up as well, so determino no longer
     * reports that deadlock. It does not model the pinning that remains on JDK 24 and later, such as native frames.
     *
     * <p>The default is {@code virtualThreads(0, 21)}: 0 carriers means as many as {@link #processors}, and the
     * JDK 21 rules apply whatever JDK the host runs, so a run behaves the same on any host. JDK 21 is the most
     * deployed JDK with virtual threads, and its pinning is the one that deadlocks. A deadlock's detail says when it
     * assumed pinning ("pinned (JDK 21 rules; set virtualThreads(.., 25))").
     *
     * <p>Set {@code carriers} to find a program that needs more carriers than it has. Set {@code jdk} to 24 or later
     * to check the program as it will run on a newer JDK. {@code carriers} must be at least 0 and {@code jdk} at
     * least 21.
     */
    public S virtualThreads(int carriers, int jdk) {
        if (carriers < 0) {
            throw new IllegalArgumentException("carriers: at least 0 (as many as the processors), not " + carriers);
        }
        if (jdk < 21) {
            throw new IllegalArgumentException("virtual threads: JDK 21 or later, not " + jdk);
        }
        return with(
                settings.toBuilder().carriers(carriers).virtualThreadJdk(jdk).build());
    }

    /**
     * Sets the default time zone the program sees: {@code TimeZone.getDefault()}, {@code ZoneId.systemDefault()}, the
     * {@code user.timezone} property, and the zone the JDK's code uses where none is given ({@code Calendar},
     * {@code Date.toString}, {@code SimpleDateFormat}, {@code LocalDateTime.now()}). The host's own zone is not visible
     * to the program, nor to the JDK's code when the host agent is loaded, so a run gives the same results on any
     * host. A program's {@code TimeZone.setDefault} is its own. A {@code user.timezone} property given for a node
     * ({@link Cluster.Node}) overrides this zone for that node.
     *
     * <p>Default UTC. Change it to check code that formats or parses dates, or works out day boundaries, in the zone
     * its users have. Cost: little or none.
     */
    public S timeZone(java.time.ZoneId zone) {
        java.util.Objects.requireNonNull(zone);
        return with(settings.toBuilder().timeZone(zone).build());
    }

    /**
     * Sets the default locale the program sees: {@code Locale.getDefault()} for every category, the
     * {@code user.language}, {@code user.country}, {@code user.script} and {@code user.variant} properties, and the
     * locale the JDK's code uses where none is given ({@code String.format}, {@code toUpperCase()},
     * {@code SimpleDateFormat}, {@code DateTimeFormatter.ofPattern}). The host's own locale is not visible
     * to the program, nor to the JDK's code when the host agent is loaded. A program's {@code Locale.setDefault} is
     * its own. A {@code user.language} or {@code user.country} property given for a node ({@link Cluster.Node})
     * overrides this locale for that node.
     *
     * <p>Default {@code en-US}, the most common default of a real JVM, which code is most often tested in
     * ({@code Locale.ROOT} is no user's). Change it to check code whose output depends on the locale, such as number
     * and date formats, or case conversion in Turkish. The default charset the program sees is always UTF-8, as on a
     * JDK since 18, whatever the locale or the host; JDK code outside the sandbox reads the host's. Cost: little or
     * none.
     */
    public S locale(java.util.Locale locale) {
        java.util.Objects.requireNonNull(locale);
        return with(settings.toBuilder().locale(locale).build());
    }

    /**
     * Sets the policy for JDK code that would reach the real outside world (the host's files, network,
     * resolver or processes) instead of the run's simulated one (default {@link RealIo#fromProperty()}). Where the
     * policy's {@link RealIo.Action} for a kind of reach is {@code FAIL} ({@link RealIo#DEFAULT}'s for most), the run
     * ends {@code UNSUPPORTED} before the call, naming the JDK API and the program's frame that called it; {@code REPORT}
     * lets the call through and says so, once per site.
     */
    public S realIo(RealIo policy) {
        java.util.Objects.requireNonNull(policy);
        return with(settings.toBuilder().realIo(policy).build());
    }

    // What may happen to a run from outside.

    /**
     * Lets any blocking call that can be interrupted (sleep, join, wait, park) be interrupted from outside the
     * program: a choice at each one, which a search explores and a schedule replays, on the threads {@code threads}
     * names: globs on their names, comma-separated, {@code *} for any characters and {@code !} to leave threads out
     * ({@code "*"}, {@code "worker-*"}, {@code "!main"}).
     */
    public S interrupts(String threads) {
        java.util.function.Predicate<String> who = nz.rd.determino.internal.scope.ThreadNames.parse(threads);
        String t = threads.trim();
        return with(settings.toBuilder()
                .machine(settings.machine.interrupting(who))
                .interruptThreads(t)
                .build()
                .set(Option.INTERRUPTS, true));
    }

    /**
     * Lets any blocking call that can be interrupted (sleep, join, wait, park) be interrupted from outside the program, on
     * every thread: a choice at each one, which a search explores and a schedule replays. {@link #interrupts(String)}
     * limits it to some threads.
     */
    public S interrupts() {
        return with(Option.INTERRUPTS);
    }

    /** Turns {@link #interrupts()} on or off; off by default. */
    public S interrupts(boolean on) {
        return with(Option.INTERRUPTS, on);
    }

    /** {@link #interrupts(boolean)}: on every thread, or off. */
    private S interruptsEverywhere(boolean on) {
        return with(settings.toBuilder()
                .machine(settings.machine.interrupting(null))
                .interruptThreads(nz.rd.determino.internal.scope.ThreadNames.ALL)
                .build()
                .set(Option.INTERRUPTS, on));
    }

    /**
     * Lets a wait, a park or a selector's select return with nobody having woken it: a choice at each one.
     *
     * <p>Use it to check that waits are in loops that test their condition.
     */
    public S spuriousWakeups() {
        return with(Option.SPURIOUS_WAKEUPS);
    }

    /** Turns {@link #spuriousWakeups()} on or off; by default as the {@link Edition} has it. */
    public S spuriousWakeups(boolean on) {
        return with(Option.SPURIOUS_WAKEUPS, on);
    }

    /**
     * Salts identity hashes: each salt gives every object a different hash, the same in every run, so
     * hash-ordered iteration (a {@code HashSet} of objects that don't define {@code hashCode}) comes out in another
     * order that replays. Run a test under several salts to check it doesn't rely on one order.
     */
    public S hashSalt(long salt) {
        return withMachine(o -> o.salted(salt));
    }

    /**
     * Lets the JVM fail the program: each of {@code kinds} at the places it really happens ({@code OUT_OF_MEMORY}
     * at allocations, the program's and those of the JDK's code inside, {@code THREAD_START} at {@code Thread.start}),
     * on the threads {@code threads} names (as {@link #interrupts(String)} names them: {@code "*"} for every thread,
     * {@code "!main"} for all but main). Each is a choice, which a search explores and a random oracle takes with
     * {@code probability}.
     */
    public S faults(double probability, String threads, nz.rd.determino.Fault... kinds) {
        java.util.function.Predicate<String> who = nz.rd.determino.internal.scope.ThreadNames.parse(threads);
        String t = threads.trim();
        if (kinds.length == 0) {
            throw new IllegalArgumentException("faults: name at least one kind of fault, e.g. Fault.OUT_OF_MEMORY");
        }
        java.util.Set<nz.rd.determino.Fault> set = java.util.EnumSet.copyOf(java.util.Arrays.asList(kinds));
        boolean entries =
                set.contains(nz.rd.determino.Fault.STACK_OVERFLOW) || set.contains(nz.rd.determino.Fault.CLASS_INIT);
        Program p = entries && !program.rewriting.entryFaults()
                ? program.with(program.rewriting.withEntryFaults(true))
                : program;
        return with(
                p,
                settings.toBuilder()
                        .machine(settings.machine.faulting(probability, who, set))
                        .faultThreads(t)
                        .build());
    }

    /**
     * Adds a fault point. At the entry and at each normal exit of the methods {@code method} names
     * ({@code "pkg.Class$Inner#name"}, every overload; or {@code "pkg.Class#*"}, every method the class declares but
     * its static initialiser), the handler the program gave {@code Guest.onFaultPoint} is
     * called on the thread there, with {@code "Class$Inner#name:entry"} or {@code ":exit"} and the receiver (null in a
     * static method or a constructor); it may crash the thread's own host there.
     */
    public S faultPoint(String method) {
        nz.rd.determino.internal.scope.Scope.methods(method, "faultPoint");
        java.util.Set<String> points = new java.util.TreeSet<>(program.rewriting.faultPoints());
        points.add(method.trim());
        return with(program.rewriting.withFaultPoints(points));
    }

    /**
     * Ends each run as {@code STEP_LIMIT} after {@code steps} steps (the engine's default is a million):
     * a search over a program that may spin for ever wastes less on each such run.
     */
    public S stepLimit(long steps) {
        if (steps <= 0) {
            throw new IllegalArgumentException("a step limit is positive: " + steps);
        }
        return with(settings.toBuilder().stepLimit(steps).build());
    }

    // Time.

    /**
     * Ends each run as {@code TIME_LIMIT} once the virtual clock passes {@code limit}: for a program that
     * may wait for ever (a retry loop, a server), an end that isn't a step limit.
     */
    public S timeLimit(java.time.Duration limit) {
        java.util.Objects.requireNonNull(limit, "timeLimit: a duration, as Duration.ofSeconds(5)");
        if (limit.isNegative() || limit.isZero()) {
            throw new IllegalArgumentException("time limit of " + limit + ": must be positive");
        }
        long nanos = limit.compareTo(java.time.Duration.ofNanos(Engine.NEVER)) >= 0 ? Engine.NEVER : limit.toNanos();
        return with(settings.toBuilder().timeLimit(nanos).build());
    }

    /**
     * Lets virtual time pass while threads could still run: moving the clock on ahead of a thread that could run is a
     * departure, which a search can try. By default time passes only when nothing can step, so a timeout never rescues, or
     * preempts, work in progress.
     *
     * <p>Use it to find a timeout that the work would otherwise always beat.
     */
    public S busyTime() {
        return with(Option.BUSY_TIME);
    }

    /** Turns {@link #busyTime()} on or off; by default as the {@link Edition} has it. */
    public S busyTime(boolean on) {
        return with(Option.BUSY_TIME, on);
    }

    /**
     * Treats these methods (each {@code "pkg.Class#method"}, every overload, or {@code "pkg.Class#*"}, every
     * method the class declares) as spin waits: a thread about to step in one counts as waiting, so that time may pass
     * while it spins (a spin loop with no spin hint, waiting for a timeout). A thread that calls
     * {@code Thread.onSpinWait} or {@code yield} counts as waiting anyway. Each call adds to the methods given before.
     */
    public S spinWaits(String... methods) {
        java.util.List<String> in = settings.waitingIn;
        for (String m : methods) {
            nz.rd.determino.internal.scope.Scope.methods(m, "spinWaits");
            if (!in.contains(m.trim())) {
                java.util.List<String> more = new java.util.ArrayList<>(in);
                more.add(m.trim());
                in = java.util.List.copyOf(more);
            }
        }
        java.util.List<String> all = in;
        return with(settings.toBuilder().waitingIn(all).build());
    }

    /**
     * Tells determino that the loops {@code loop} names are busy-wait loops. A thread in such a loop, once it has looked
     * at the same shared things two turns running, stands aside so that other threads can run, as if it had called
     * {@code Thread.onSpinWait()}. It does so whatever the loop writes and whatever its local variables do.
     *
     * <p>By default determino decides for itself which loops are spins. A stall it gets wrong is recovered by replay
     * when it can be (see {@link #strictStalls}), and otherwise ends {@code STEP_LIMIT}, with a report that names the
     * loops and how to write them here. Use this method to fix that, or to say so before the run. A rule narrows what
     * a search sees, as the loop no longer takes turns while it waits. Each call adds a rule. {@code loop} is
     * {@code "pkg.Class#method[n]"} (the method's nth loop, from 1, in bytecode order: it stays the same when lines
     * move),{@code "pkg.Class#method:line"} (the loop whose head is on that line),
     * {@code "pkg.Class#method"} (every loop in it), {@code "pkg.Class#*"} or {@code "pkg.*"} (every loop in the
     * package's classes, not its subpackages'): the class's binary name, a library's or a JDK class's brought inside
     * as well as the program's own. Where rules disagree, the one that names the loop most closely wins (a place or
     * line, then a method, a class, a package), and work wins a tie.
     */
    public S spinLoop(String loop) {
        java.util.Objects.requireNonNull(loop, "spinLoop: a loop rule, as pkg.Class#method[n]");
        nz.rd.determino.internal.sandbox.LoopRules.check(loop);
        return with(settings.toBuilder()
                .loopRules(settings.loopRules.with(loop, true))
                .build());
    }

    /**
     * Treats the loops {@code loop} names ({@link #spinLoop}'s form) as work: they never stand aside unless
     * they call {@code Thread.onSpinWait()}, {@code yield} or the like. For a loop determino takes for a spin that does
     * get somewhere.
     */
    public S workingLoop(String loop) {
        java.util.Objects.requireNonNull(loop, "workingLoop: a loop rule, as pkg.Class#method[n]");
        nz.rd.determino.internal.sandbox.LoopRules.check(loop);
        return with(settings.toBuilder()
                .loopRules(settings.loopRules.with(loop, false))
                .build());
    }

    /**
     * Makes spin detection less strict in the loops {@code loops} names ({@link #spinLoop}'s forms). Normally a loop
     * that writes something counts as making progress. Here, a turn of the loop counts as changing nothing if every
     * location it wrote (a field, an array element, an atomic, a monitor) is one that no other thread has read or
     * written since the loop began. What its local variables and inner loops carry from turn to turn is ignored. Two
     * such turns in a row that look at the same shared things make the loop stand aside, as for {@link #spinLoop}.
     * Code determino can't see inside, and a location another thread has touched, still count as a change.
     *
     * <p>Off by default: no loop is treated this way unless named. Meant for {@code "pkg.Class#*"} or
     * {@code "pkg.*"}, a library's code that is known to wait, where a spin keeps writing its own bookkeeping.
     *
     * <p>It can be wrong. A loop that does get somewhere on its own (a private cursor it moves now and then, a bounded
     * back-off) stands aside too, and goes on only on the spinners' turns, as time passes for it. A timeout elsewhere
     * may then fire that would never fire on a real JVM. A {@link #spinLoop} or {@link #workingLoop} rule that names a
     * loop wins over this. Like {@link #spinLoop}, it leaves behaviours out, so a search may miss a bug.
     */
    public S aggressiveSpins(String loops) {
        java.util.Objects.requireNonNull(loops, "aggressiveSpins: a loop rule, as pkg.Class#method[n]");
        nz.rd.determino.internal.sandbox.LoopRules.check(loops);
        return with(settings.toBuilder()
                .loopRules(settings.loopRules.withAggressive(loops))
                .build());
    }

    /**
     * Makes a run that ends at the step limit report {@code STEP_LIMIT} (with its {@link Outcome#stall()} report), and
     * stops determino retrying it with a guess. The program then never gets an outcome that rests on a spin assumed by
     * stall recovery. (The spin heuristic and the {@link #spinLoop} and {@link #aggressiveSpins} rules still apply.)
     *
     * <p>Off by default, which means recovery: a run that stalls in a loop spin detection took for work is replayed, by
     * the same schedule, assuming the loop the report names is a spin ({@link #spinLoop}), then if it still stalls the next
     * one too, at most three; a replay that gets past the stall is the run's outcome, and its label says what it assumed
     * ({@code "x [assumed spin: pkg.Q#poll[1]]"}, {@link Outcome#assumed}). A stall recovery can't get past (a loop that
     * really never ends, no loop to name) stays as it was, and its report says what was tried. A run that ends at the time
     * limit is never recovered: time passes only while nothing else can step, so every thread was waiting, and taking a
     * loop for a spin can't change that.
     *
     * <p>In a search, a recovered run is one run under its assumption: the search goes on from the run as it stalled, as it
     * would have, so it is as complete as before for the program as it is; for the program under the assumption, only those
     * recovered runs are seen. To search it, add the rule ({@link #spinLoop}).
     *
     * <p>Turn it on when you want every stall shown as it is, or when an outcome must not depend on a guess.
     *
     * <p>Cost: none; recovery costs 77 more runs over a corpus of loop shapes (2.5%), which this saves.
     */
    public S strictStalls() {
        return with(Option.STRICT_STALLS);
    }

    /** Turns {@link #strictStalls()} on or off; off by default: stall recovery. */
    public S strictStalls(boolean on) {
        return with(Option.STRICT_STALLS, on);
    }

    /** How many loops recovery assumes spins, one more each replay, before it leaves a stall as it is. */
    static final int STALL_RECOVERIES = 3;

    /**
     * {@code stalled} recovered ({@link #strictStalls}), or as it was (its report saying what recovery tried) if it
     * can't be: its schedule replayed leniently by {@code body} under these settings with one more spin rule at a time.
     * {@code fair}: as runs are by default (a search's aren't).
     */
    Explorer.Recovered recover(
            Outcome stalled,
            java.util.function.Function<Settings, nz.rd.determino.internal.engine.Body> body,
            boolean fair) {
        return attempt(stalled, body, fair).recovered;
    }

    /** What recovery made of a stall, and the rules it assumed on the way. */
    private record Attempt(Explorer.Recovered recovered, java.util.List<String> tried) {}

    private Attempt attempt(
            Outcome stalled,
            java.util.function.Function<Settings, nz.rd.determino.internal.engine.Body> body,
            boolean fair) {
        if (settings.on(Option.STRICT_STALLS)
                || stalled.kind() != Outcome.Kind.STEP_LIMIT
                || stalled.stallRules().isEmpty()) {
            return new Attempt(new Explorer.Recovered(null, 0), java.util.List.of());
        }
        java.util.List<String> assumed = new java.util.ArrayList<>();
        Outcome o = stalled;
        int runs = 0;
        while (assumed.size() < STALL_RECOVERIES) {
            String next = null;
            for (String rule : o.stallRules()) {
                if (!assumed.contains(rule)) {
                    next = rule;
                    break;
                }
            }
            if (next == null) {
                break;
            }
            assumed.add(next);
            java.util.List<String> rules = java.util.List.copyOf(assumed);
            nz.rd.determino.internal.sandbox.LoopRules loopRules = settings.loopRules;
            for (String rule : rules) {
                loopRules = loopRules.with(rule, true);
            }
            Settings s = settings.toBuilder().loopRules(loopRules).build();
            Config c = configure(s, new Config(Oracle.replay(stalled.schedule(), true)));
            if (!fair) {
                c = c.fairness(new Engine.Fairness(
                        Integer.MAX_VALUE,
                        Integer.MAX_VALUE,
                        Integer.MAX_VALUE,
                        c.fairness().maxPause(),
                        c.fairness().spin()));
            }
            o = Engine.run(body.apply(s), c);
            runs++;
            if (o.kind() == Outcome.Kind.PRUNED || o.kind() == Outcome.Kind.DIVERGED) {
                break;
            }
            if (o.kind() != Outcome.Kind.STEP_LIMIT) {
                return new Attempt(new Explorer.Recovered(o.assuming(rules), runs), rules);
            }
        }
        return new Attempt(new Explorer.Recovered(null, runs), java.util.List.copyOf(assumed));
    }

    /** {@code o}, or what recovery makes of it ({@link #recover}); a stall it can't get past says what was tried. */
    Outcome recovered(Outcome o, java.util.function.Function<Settings, nz.rd.determino.internal.engine.Body> body) {
        Attempt a = attempt(o, body, true);
        if (a.recovered.outcome() != null) {
            return a.recovered.outcome();
        }
        if (a.tried.isEmpty()) {
            return o;
        }
        String tried = "Stall recovery replayed this run assuming "
                + String.join(
                        ", then also ",
                        a.tried.stream()
                                .map(rule -> "spinLoop(\"" + rule + "\")")
                                .toList()) + ", and it still stalled (or diverged).";
        return nz.rd.determino.internal.engine.Making.it()
                .outcome(
                        o.kind(),
                        o.detail(),
                        o.output(),
                        o.schedule(),
                        o.steps(),
                        o.choices(),
                        o.virtualNanos(),
                        o.traceHash(),
                        o.thrown(),
                        o.uncaught(),
                        o.stall() + "\n" + tried,
                        o.stallRules(),
                        o.assumed(),
                        o.exitStatus());
    }

    /**
     * Treats a loop with no spin hint as a spin when it looks at the same shared things two turns running (spin
     * detection): the thread then stands aside, as if it called {@code Thread.onSpinWait()}. On by default.
     *
     * <p>Turn it off to compare with what detection finds: then only a spin hint, a yield, a {@link #spinWaits} method or a
     * {@link #spinLoop} rule makes a thread stand aside. Detection cuts usual-run steps by about 4x and search runs by
     * about 2x, measured over a corpus of loop shapes.
     */
    public S spinHeuristic() {
        return with(Option.SPIN_HEURISTIC);
    }

    /** Turns {@link #spinHeuristic()} on or off; on by default. */
    public S spinHeuristic(boolean on) {
        return with(Option.SPIN_HEURISTIC, on);
    }

    /**
     * Lets spin detection follow each thread's loops {@code depth} deep (4 by default, at least 1). Past
     * the limit fewer loops are taken for spins, never more: a spin round loops nested deeper may go on to the step
     * limit.
     */
    public S loopDepthLimit(int depth) {
        new Engine.Loops(depth, settings.loops().carried());
        return with(settings.toBuilder()
                .rules(settings.rules.with(Option.LOOP_DEPTH_LIMIT, null, depth))
                .build());
    }

    /**
     * Lets spin detection compare up to {@code carried} values a loop's turn carries round, its own and
     * those of loops inside it (256 by default; 0 compares none). Past the limit fewer loops are taken for spins, never
     * more: a spin that carries more may go on to the step limit.
     */
    public S loopCarriedLimit(int carried) {
        new Engine.Loops(settings.loops().depth(), carried);
        return with(settings.toBuilder()
                .rules(settings.rules.with(Option.LOOP_CARRIED_LIMIT, null, carried))
                .build());
    }

    // The collector.

    /**
     * Adds a garbage collector: {@code System.gc()} collects, and with {@code probability} so does any
     * allocation of the program's (a choice of the schedule; 0 for only when asked). A collection clears the weak and
     * phantom references whose referents nothing in the run still reaches, and the run's own Reference Handler thread
     * enqueues them; cleaners run on their own threads, in the run. Without this nothing is ever cleared: the
     * references keep what they refer to.
     */
    public S gc(double probability) {
        if (!(probability >= 0 && probability <= 1)) { // -1, "no collector", is the machine's own word for it.
            throw new IllegalArgumentException("gc probability " + probability + ": must be between 0 and 1");
        }
        return with(settings.toBuilder()
                .machine(settings.machine.collecting(probability))
                .build());
    }

    /**
     * Gives the run its own tracing collector: a collection clears exactly what nothing in the run reaches, the same on
     * every host and in every replay, whatever the host's compiler did with a dead local. Collections still happen only
     * where {@link #gc} says (this turns on {@code System.gc()} if nothing has).
     *
     * <p>Cost: slow; every frame, local store, call result and allocation is instrumented, and the program's classes are
     * rewritten again.
     */
    public S preciseGc() {
        return with(Option.PRECISE_GC);
    }

    /**
     * Turns {@link #preciseGc()} on or off; by default as the {@link Edition} has it; off takes {@link #shortLivedLocals} too, and a {@link #heapSize} is refused when it runs.
     */
    public S preciseGc(boolean on) {
        return with(Option.PRECISE_GC, on);
    }

    /**
     * Lets a local stop holding its object at its last use on every path (through loops and handlers), under the run's own
     * collector, as a compiled frame's dead slot does. By default it holds until its frame returns, as an interpreter's
     * does. The JLS (12.6.1) permits both, and a program that relies on either is wrong on some JVM.
     *
     * <p>Turns {@link #preciseGc} on, and costs what it costs.
     */
    public S shortLivedLocals() {
        return with(Option.SHORT_LIVED_LOCALS);
    }

    /** Turns {@link #shortLivedLocals()} on or off; by default as the {@link Edition} has it; on turns {@link #preciseGc} on. */
    public S shortLivedLocals(boolean on) {
        return with(Option.SHORT_LIVED_LOCALS, on);
    }

    /**
     * Gives the run's own collector a heap of {@code bytes}: an allocation that doesn't fit collects
     * first (soft references too) and fails with an {@code OutOfMemoryError} if it still doesn't. Which allocation that
     * is depends on what the program has kept, not on the schedule's luck or the host's memory.
     */
    public S heapSize(long bytes) {
        if (bytes <= 0) {
            throw new IllegalArgumentException("a heap of " + bytes + " bytes: must be positive");
        }
        return withMachine(o -> o.heap(bytes)).implying(Option.HEAP_SIZE);
    }

    // Disks and processes.

    /** Puts a file on the disk (in a cluster, on every host's) when it starts: synced, its directories there. */
    public S file(String path, String content) {
        java.util.Objects.requireNonNull(path, "file: the file's path, as /work/a.txt");
        java.util.Objects.requireNonNull(content, "file: the file's content, \"\" for an empty file");
        String p = Disks.norm(path);
        return with(settings.toBuilder()
                .files(Settings.plus(settings.files, p, content))
                .build());
    }

    /**
     * Makes the operating system write data back after {@code delay}: a crash or power cut keeps what was
     * last changed at least that long before it, synced or not.
     */
    public S diskWriteback(java.time.Duration delay) {
        long millis = millis(delay, "disk writeback");
        return with(settings.toBuilder().writebackMillis(millis).build());
    }

    /**
     * Makes directory entries need a sync: a rename or delete is durable only once its directory is synced, or a later sync
     * of a new file commits it, and a power cut may undo the latest of them, in order.
     *
     * <p>Use it to check crash safety of code that renames files into place.
     */
    public S directorySync() {
        return with(Option.DIRECTORY_SYNC);
    }

    /** Turns {@link #directorySync()} on or off; by default as the {@link Edition} has it. Off, a rename or delete is durable at once. */
    public S directorySync(boolean on) {
        return with(Option.DIRECTORY_SYNC, on);
    }

    /**
     * Sets a system property (in a cluster, on every node). Every run's {@code System.getProperties()}
     * starts from a fixed set (a Linux machine, user {@code guest} in {@code /home/guest}: nothing of the real host),
     * and these.
     */
    public S property(String key, String value) {
        java.util.Objects.requireNonNull(key, "property: the property's name");
        java.util.Objects.requireNonNull(value, () -> "property " + key + ": its value");
        return with(settings.toBuilder()
                .properties(Settings.plus(settings.properties, key, value))
                .build());
    }

    /** Sets an environment variable (in a cluster, on every node): {@code System.getenv()} has these and nothing else. */
    public S env(String name, String value) {
        java.util.Objects.requireNonNull(name, "env: the variable's name");
        java.util.Objects.requireNonNull(value, () -> "env " + name + ": its value");
        return with(settings.toBuilder()
                .env(Settings.plus(settings.env, name, value))
                .build());
    }

    /**
     * Runs shutdown hooks at an exit, or at the natural end, as a JVM does; on by default. Off, they never run;
     * {@code addShutdownHook} and {@code removeShutdownHook} work as usual either way.
     */
    public S shutdownHooks() {
        return with(Option.SHUTDOWN_HOOKS);
    }

    /** Turns {@link #shutdownHooks()} on or off; on by default. */
    public S shutdownHooks(boolean on) {
        return with(Option.SHUTDOWN_HOOKS, on);
    }

    // The network.

    /**
     * Limits each network connection to {@code bytes} one way, in flight and unread: a
     * non-blocking write takes what fits (perhaps nothing), a blocking one waits for room, and a selector reports
     * {@code OP_WRITE} when there is some. Backpressure, as a socket's buffers give it.
     */
    public S networkCapacity(int bytes) {
        return withMachine(o -> o.capacity(bytes));
    }

    /**
     * Makes network bytes take between {@code min} and {@code max} of virtual time to arrive (to the
     * millisecond): the least is the usual option; the most, and halfway between, are departures. Order is kept, as
     * TCP keeps it.
     */
    public S networkLatency(java.time.Duration min, java.time.Duration max) {
        long minMillis = millis(min, "network latency");
        long maxMillis = millis(max, "network latency");
        return withMachine(o -> o.latency(minMillis, maxMillis));
    }

    /** {@code d} in whole milliseconds, the unit the sandbox keeps it in; refused if negative or finer. */
    static long millis(java.time.Duration d, String what) {
        java.util.Objects.requireNonNull(d, () -> what + ": a duration, as Duration.ofMillis(5)");
        if (d.isNegative()) {
            throw new IllegalArgumentException(what + " of " + d + ": must not be negative");
        }
        if (d.getNano() % 1_000_000 != 0) {
            throw new IllegalArgumentException(what + " of " + d + ": give whole milliseconds");
        }
        return d.toMillis();
    }

    /**
     * Lets the network lose a datagram, or deliver it twice: each a choice at the send, which a random
     * oracle makes with these probabilities. Datagrams may also arrive in any order: the schedule decides when each
     * is delivered.
     */
    public S datagrams(double loss, double duplication) {
        return withMachine(o -> o.datagrams(loss, duplication));
    }

    /**
     * Lets network connections reset: at each read that has data and each write, with this
     * probability under a random oracle, a choice. Both ends see "Connection reset".
     */
    public S networkResets(double probability) {
        return withMachine(o -> o.resets(probability));
    }

    /** Gives each host these network interfaces (by default {@link NetworkInterfaces#TYPICAL}). */
    public S networkInterfaces(NetworkInterfaces preset) {
        java.util.Objects.requireNonNull(preset, "networkInterfaces: a preset, as NetworkInterfaces.TYPICAL");
        return withMachine(o -> o.interfaces(preset));
    }

    // Seeing a run.

    /**
     * Sends each run's notes to {@code notes}: what it notes ({@code Guest.note}, {@code noteStack}, and {@code noteThreads}'s dump of
     * every thread), its probe hits and recorded logs go to {@code notes}, one string each, with the virtual time and
     * the thread; objects by stable names, never by their {@code toString}. Notes take no steps: a recorded run is the
     * run it would have been. As a {@link nz.rd.determino.trace.Trace}: {@link #recording}.
     */
    public S notes(java.util.function.Consumer<String> notes) {
        return with(settings.toBuilder().notes(notes).build());
    }

    /**
     * Records each run into {@code recording} as a trace: its notes, probe hits ({@link #probe}) and, with
     * {@link #recordLogs}, its log records. Recording takes no steps and makes no decisions: a recorded run is the
     * run it would have been. So search without it, and replay with it.
     */
    public S recording(Recording recording) {
        return with(settings.toBuilder().recording(recording).build());
    }

    /**
     * Adds a probe: each entry to {@code method} ({@code "pkg.Class$Inner#name"}, every overload; or
     * {@code "pkg.Class#*"}, every method the class declares) is recorded, if the run is recording, as
     * {@code "Class$Inner#name on Receiver#n"} with the program's stack. The program's code is unchanged.
     */
    public S probe(String method) {
        nz.rd.determino.internal.scope.Scope.methods(method, "probe");
        java.util.Set<String> probes = new java.util.TreeSet<>(program.rewriting.probes());
        probes.add(method.trim());
        return with(program.rewriting.withProbes(probes));
    }

    /**
     * Records {@code java.util.logging}'s records too, if it is recording: the logger's name as the
     * source, the message unformatted with each {@code {n}} as {@code {}}. Each record a logger lets through (by the
     * run's own levels and filters: {@code java.util.logging} is the run's, inside) is recorded, whatever its handlers;
     * recording them changes nothing.
     */
    public S recordLogs() {
        return with(settings.toBuilder().recordingLogs(true).build());
    }

    /**
     * Shows where a long run is while it runs: every {@code every} of real time, every thread's state and
     * stack goes to {@code file} (replacing the last), and a line to {@code file + ".log"} (wall and virtual time,
     * steps). For a run that seems stuck; it doesn't change the run.
     */
    public S snapshots(java.nio.file.Path file, java.time.Duration every) {
        java.util.Objects.requireNonNull(file);
        java.util.Objects.requireNonNull(every);
        if (every.isNegative() || every.isZero()) {
            throw new IllegalArgumentException("snapshots every " + every + ": must be positive");
        }
        return with(settings.toBuilder().snapshots(file).snapshotEvery(every).build());
    }

    /**
     * Every run holds {@code order} between its events, whatever makes the choices: a single run, a search (which
     * tries every run within its bound in which the order holds) and a replay alike. A thread about to take a step
     * the order doesn't allow yet waits, as if for a lock; nothing is chosen, so a schedule found under an order
     * replays under the same order. Null for none.
     */
    public S holding(Order order) {
        return with(
                settings.toBuilder().order(order == null ? null : order.copy()).build());
    }

    // What Scenario and Cluster run with.

    /** The engine's config for one run under {@code oracle}, with these settings' time limit and clock. */
    Config config(Oracle oracle) {
        return configure(new Config(Script.driving(oracle)));
    }

    /** {@code config} with these settings ({@link Settings#configure}), its runs' schedules carrying {@link #describe()}. */
    Config configure(Config config) {
        return configure(settings, config);
    }

    /** {@code config} with {@code s}, this sandbox's settings with more rules (stall recovery's), described as they are. */
    Config configure(Settings s, Config config) {
        Config c = s.configure(config).options(described(s)).edition(s.edition.text());
        if (s.order == null) {
            return c;
        }
        Order.Run state = s.order.start(); // Each run its own: what has happened is a fact about one run.
        return c.holding(state).listening(state);
    }

    /**
     * The options a run of this is made under, on one line: the memory model, then the edition's text, then each
     * {@link Option} that isn't as the model has it by default, in the table's order, as a rule in the grammar
     * {@link Option#with(Sandbox, String)} takes ({@code loadBuffering}, {@code hoistedReads=false},
     * {@code hoistedReads(com.acme.**)=false}, {@code processors=4}, {@code treat(com.acme.**)=THREAD_SAFE}). So two runs
     * under the same options in force say the same
     * however they were set: {@code "X86_64 2026-12-typical loadBuffering=false stepLimit=5000 strictStalls"}; the defaults under the
     * minimal edition say {@code "SEQUENTIAL 2026-12-minimal"}. Recording, notes, probes, properties, environment variables and files aren't options of the model,
     * and aren't said. A run's {@link nz.rd.determino.run.Schedule#options()} is this, and {@link Scenario#replay}
     * compares it.
     */
    public String describe() {
        return describe(program, settings);
    }

    static String describe(Program program, Settings s) {
        return Option.describe(program, s);
    }

    /** The last settings {@link #configure} described, and how: each run of a search is configured with the same ones. */
    private record Described(Settings settings, String text) {}

    private volatile Described lastDescribed;

    /** {@link #describe(Program, Settings)}, once per {@link Settings} (immutable) in a row. */
    private String described(Settings s) {
        Described d = lastDescribed;
        if (d == null || d.settings() != s) {
            d = new Described(s, describe(program, s));
            lastDescribed = d;
        }
        return d.text();
    }

    /**
     * Null if {@code schedule} was recorded under the options a replay of it runs under here ({@link #replayedUnder}),
     * or doesn't say ({@link nz.rd.determino.run.Schedule#options()}); else a line saying both, for a replay to report.
     */
    public String optionsMismatch(nz.rd.determino.run.Schedule schedule) {
        return mismatch(schedule, replayedUnder(schedule).describe());
    }

    /**
     * What a replay of {@code schedule} runs under: its recorded edition ({@link #recordedEdition}), the spins it
     * assumed, and {@link #busyTime()} if its options have it on (a scripted run turns it on).
     */
    final S replayedUnder(nz.rd.determino.run.Schedule schedule) {
        S under = recordedEdition(schedule);
        if (Option.busyTimeOn(schedule.options())) {
            under = under.busyTime(true);
        }
        for (String rule : schedule.assumed()) {
            under = under.spinLoop(rule); // What the run assumed when it was recovered.
        }
        return under;
    }

    /**
     * Null if {@code schedule} was recorded under the options {@code now} describes and by this engine, or doesn't
     * say; else a line saying what differs. The options are compared as rules ({@link Option#describedRules}), so a
     * line recorded in an older form that says the same rules matches. What differs: the options, or the engine and its schedule format (a fix to the engine
     * may have changed what the schedule's departures mean).
     */
    static String mismatch(nz.rd.determino.run.Schedule schedule, String now) {
        String recorded = schedule.options();
        String options = recorded == null
                        || recorded.equals(now)
                        || Option.describedRules(recorded).equals(Option.describedRules(now))
                ? null
                : "the schedule was recorded under other options: " + recorded + "; replayed under: " + now;
        String by = schedule.engine();
        String engine = by == null || by.equals(nz.rd.determino.run.Schedule.ENGINE)
                ? null
                : "the schedule was recorded by another engine: " + by + "; replayed by: "
                        + nz.rd.determino.run.Schedule.ENGINE;
        return options == null ? engine : engine == null ? options : options + "; " + engine;
    }

    /**
     * {@code o}, the replay of {@code schedule} under the options {@code now} describes; {@code DIVERGED}, saying which,
     * if it ended without reaching a departure or a hold the schedule has.
     */
    static Outcome strict(nz.rd.determino.run.Schedule schedule, Outcome o, String now) {
        String mismatch = mismatch(schedule, now);
        if (o.kind() == Outcome.Kind.DIVERGED) {
            return mismatch == null ? o : diverged(o, o.detail() + " (" + mismatch + ")");
        }
        java.util.Set<nz.rd.determino.run.Choice.Key> taken = new java.util.HashSet<>();
        for (nz.rd.determino.run.Schedule.Departure d : o.schedule().departures()) {
            taken.add(d.key());
        }
        for (nz.rd.determino.run.Schedule.Departure d : schedule.departures()) {
            if (!taken.contains(d.key())) {
                return diverged(
                        o,
                        "the run ended without reaching " + d.key()
                                + (d.description() == null ? "" : " (when recorded: " + d.description() + ")")
                                + (mismatch == null ? "" : " (" + mismatch + ")"));
            }
        }
        java.util.Map<java.util.List<Object>, nz.rd.determino.run.Schedule.Hold> held = new java.util.HashMap<>();
        for (nz.rd.determino.run.Schedule.Hold h : o.schedule().holds()) {
            held.put(java.util.List.of(h.agent(), h.from()), h);
        }
        for (nz.rd.determino.run.Schedule.Hold h : schedule.holds()) {
            nz.rd.determino.run.Schedule.Hold ran = held.get(java.util.List.of(h.agent(), h.from()));
            if (ran == null) {
                return diverged(
                        o,
                        "the run ended without reaching " + h.from() + ", where " + h.agent() + " was held"
                                + (h.description() == null ? "" : " (when recorded: " + h.description() + ")")
                                + (mismatch == null ? "" : " (" + mismatch + ")"));
            }
            if (!java.util.Objects.equals(ran.to(), h.to())) {
                // Shrinking may drop the departure that reached it: the agent then stays held to the end, unsaid.
                return diverged(
                        o,
                        "the run ended without reaching " + h.to() + ", where " + h.agent() + " was let go"
                                + (ran.to() == null ? "" : " (it was let go at " + ran.to() + ")")
                                + (h.description() == null ? "" : " (when recorded: " + h.description() + ")")
                                + (mismatch == null ? "" : " (" + mismatch + ")"));
            }
        }
        return o;
    }

    /** {@code o}, {@code DIVERGED} as {@code detail} says. */
    private static Outcome diverged(Outcome o, String detail) {
        return nz.rd.determino.internal.engine.Making.it()
                .outcome(
                        Outcome.Kind.DIVERGED,
                        detail,
                        o.output(),
                        o.schedule(),
                        o.steps(),
                        o.choices(),
                        o.virtualNanos(),
                        o.traceHash(),
                        null,
                        java.util.List.of(),
                        null,
                        java.util.List.of(),
                        o.assumed(),
                        null);
    }

    /**
     * Takes the edition {@code schedule} records ({@link nz.rd.determino.run.Schedule#edition()}), if
     * it records any this release knows: what a replay runs under, so that a schedule recorded before
     * {@link Edition#LATEST} moved replays the same. Options and a model set by their own methods stay as set.
     */
    final S recordedEdition(nz.rd.determino.run.Schedule schedule) {
        if (schedule.edition() == null) {
            return with(settings);
        }
        Edition recorded;
        try {
            recorded = Edition.named(schedule.edition());
        } catch (IllegalArgumentException e) {
            return with(settings); // A later release's: the options' mismatch says so.
        }
        return edition(recorded, true); // The schedule's are a choice: its replay needs no other.
    }

    /** What a strict build says of a run given no edition: the line to add. */
    static final String NO_ANOMALIES =
            "no edition was chosen for this run, so what it models would change with the next determino."
                    + " Choose one: add .edition(Edition.E2026_12_TYPICAL) to the scenario (or .edition(Edition.LATEST), to follow each"
                    + " release); or set it for the whole build with -Ddetermino.edition=2026-12-typical (or =latest); or, for determino-junit's"
                    + " tests, put @DeterminoSettings(edition = \"2026-12-typical\") on the class or its package-info.java."
                    + " (This build has -Ddetermino.edition=required, which refuses a run that has none chosen.)";

    /** Whether the warning for an unchosen run has been printed in this JVM. Reset by tests. */
    static final java.util.concurrent.atomic.AtomicBoolean WARNED = new java.util.concurrent.atomic.AtomicBoolean();

    /** Where the warning goes. Replaced by tests. */
    static volatile java.io.PrintStream warningTo = System.err;

    /** The class whose code the run's first thread starts in (binary name), or null if it isn't one class. */
    String entryClass() {
        return null;
    }

    /**
     * The first USER rule of an access-level option that names a class exactly where it can't act (not stepped inside),
     * as {@link Program#refusedAccessRule} says, or null.
     */
    private String refusedAccessRule() {
        for (Rules.Rule r : settings.rules.rules()) {
            if (r.layer() != Rules.Layer.USER || r.run()) {
                continue;
            }
            Option.Matched m = r.option().matched();
            String exact = r.scope().exactClass();
            if (exact != null
                    && (m == Option.Matched.CODE
                            || m == Option.Matched.DECLARING_CLASS
                            || m == Option.Matched.OBJECT_CLASS)) {
                String why = program.refusedAccessRule(r.option().text() + "(" + r.scope() + ")=" + r.value(), exact);
                if (why != null) {
                    return why;
                }
            }
        }
        return null;
    }

    /** The names that the warning for a scope that names no class has been printed for in this JVM. */
    private static final Set<String> WARNED_OF = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Why a USER rule's scope can't be what was meant, or null: it names one class, and that is a package. One that names
     * nothing is warned of, once: the class may be of another version of a library, or made as the program runs.
     */
    private String refusedName() {
        for (Rules.Rule r : settings.rules.rules()) {
            String exact =
                    r.layer() != Rules.Layer.USER || r.run() ? null : r.scope().exactClass();
            Program.Named named = exact == null ? Program.Named.CLASS : program.named(exact);
            boolean treatment = r.option() == Option.STATE
                    || r.option() == Option.STEPS
                    || r.option() == Option.ORDERING
                    || r.option() == Option.CONCURRENT_USE;
            String rule = treatment ? "treat" : r.option().text();
            if (named == Program.Named.PACKAGE) {
                return rule + "(" + exact + ") is refused: " + exact + " is a package, and the scope names a"
                        + " class. Write \"" + exact + ".**\" (the package and its subpackages) or \"" + exact
                        + ".*\" (the package)";
            }
            if (named == Program.Named.NOTHING && WARNED_OF.add(exact)) {
                warningTo.println("determino: " + rule + "(" + exact + ") changes nothing: there is no class " + exact
                        + " on the program's class path or in this JDK");
            }
        }
        return null;
    }

    /** Fails now, before anything runs, if these settings can't be: this JVM, an option the memory model would ignore. */
    void check() {
        nz.rd.determino.internal.host.JdkSupport.check(); // Before anything runs: this JVM is one determino supports.
        if (!settings.editionChosen) {
            if (Edition.required()) {
                throw new IllegalStateException(NO_ANOMALIES);
            }
            if (WARNED.compareAndSet(false, true)) {
                warningTo.println("determino: ran under " + settings.edition + " (" + settings.memoryModel
                        + "), the latest; pin it with .edition(Edition." + settings.edition.name()
                        + "), @DeterminoSettings(edition = \"" + settings.edition.text()
                        + "\") on a JUnit test's class, or -D"
                        + Edition.PROPERTY + "=" + settings.edition.text());
            }
        }
        String refused = Option.firstRefusal(program, settings);
        if (refused == null) {
            refused = refusedName();
        }
        if (refused == null) {
            refused = program.refusedTreatment();
        }
        if (refused == null) {
            refused = program.refusedPool();
        }
        if (refused == null) {
            refused = Option.modelScopesRefused(settings);
        }
        if (refused == null) {
            refused = refusedAccessRule();
        }
        if (refused == null && entryClass() != null) {
            refused = program.refusedEntry(entryClass());
        }
        if (refused != null) {
            throw new IllegalArgumentException(refused);
        }
        boolean jmm = settings.memoryModel == MemoryModel.JMM;
        if (settings.historyDepth() != settings.edition.historyDepth()
                && !jmm
                && settings.memoryModel != MemoryModel.ARM64
                && settings.memoryModel != MemoryModel.ARM32
                && settings.memoryModel != MemoryModel.POWER) {
            throw new IllegalArgumentException(
                    "historyDepth() needs a model with stale reads and 2+2W (JMM, ARM64, ARM32, POWER)," + " not "
                            + settings.memoryModel);
        }
        if (settings.machine.heap() > 0 && !program.rewriting.collected()) {
            throw new IllegalArgumentException(
                    "heapSize() needs the run's own collector, and preciseGc(false) turned it off");
        }
        // The agent, whatever RealIo says: its checks in front of the JDK's natives are only part of what it does,
        // and with them off it still names a run's lambdas, keeps the JDK's clock, zone and locale the run's, and
        // makes java.io's locks the run's. A check whose policy is OFF does nothing.
        nz.rd.determino.internal.host.HostAgent.ensureInstalled();
    }

    /**
     * A run's machine, set up as these settings say, attached to the run whose first thread is {@code main}: its nodes
     * have these system properties and environments, by node name. {@code fresh}: the run checks one on reused classes
     * ({@link Program#verifyReuse}), so its nodes take new loaders.
     */
    Machine machine(
            Ctx main,
            Map<String, Map<String, String>> nodeProperties,
            Map<String, Map<String, String>> nodeEnv,
            boolean fresh) {
        Settings s = settings;
        Program p = program;
        java.util.function.Predicate<String> who =
                s.machine.interruptible() != null ? s.machine.interruptible() : name -> true;
        // With an anomaly given per scope of code, the anomalies on for the run are those on for some class's code,
        // and the machine asks the scopes at each access; with none, they are the whole answer.
        CodeScopes scopes = s.codeScopes();
        if (s.recording != null) {
            s.recording.start();
        }
        MachineConfig config = new MachineConfig(
                s.machineInForce().interrupting(Option.INTERRUPTS.on(p, s) ? who : null),
                new MachineConfig.MemoryConfig(
                        s.memoryModel,
                        anomalies(scopes),
                        scopes,
                        Option.INCOHERENT_PLAIN_READS.on(p, s),
                        s.on(Option.WORD_TEARING),
                        s.on(Option.UNALIGNED_TEARING),
                        s.historyDepth(),
                        s.dependencyOrderingRoot(),
                        s.memoryScopes(),
                        s.on(Option.STRICT_JDK)),
                new MachineConfig.JvmConfig(
                        s.realIo,
                        Option.SPURIOUS_WAKEUPS.on(p, s),
                        s.processors,
                        s.platform,
                        s.identityHashBits,
                        s.on(Option.BULK_COPY_ORDER),
                        s.carriers,
                        s.virtualThreadJdk < 24,
                        s.on(Option.SHUTDOWN_HOOKS),
                        s.loopRules.heuristic(s.on(Option.SPIN_HEURISTIC)),
                        s.timeZone,
                        s.locale),
                new MachineConfig.WorldConfig(nodeProperties, nodeEnv, s.on(Option.DIRECTORY_SYNC), s.writebackMillis),
                // A check's run is one the caller has had the notes of already: it still records (Guest.recording()
                // must answer as it did), into nothing. Its trace refills the Recording, which each run starts afresh.
                new MachineConfig.RecordingConfig(
                        fresh && s.notes != null ? line -> {} : s.notes,
                        s.recording == null ? null : s.recording::add,
                        s.recordingLogs));
        Machine m = new Machine(program, config, main.engine());
        if (fresh) {
            Program.freshClasses(m);
        }
        return m;
    }

    /**
     * The anomalies on for the run: for the whole program, or, with scopes of code given ({@code scopes} not null),
     * for some class's code. A part of the compiler layer only with the layer.
     */
    private Set<ScopedAnomaly> anomalies(CodeScopes scopes) {
        Set<ScopedAnomaly> on = EnumSet.noneOf(ScopedAnomaly.class);
        boolean layer = on(Option.COMPILER_REORDERINGS, scopes);
        CodeScopes.ANOMALIES.forEach((option, anomaly) -> {
            if (on(option, scopes) && (option.requires() != Option.COMPILER_REORDERINGS || layer)) {
                on.add(anomaly);
            }
        });
        return on;
    }

    /** Whether {@code w} is on for the whole program, or, with scopes of code given ({@code scopes} not null), for some class's code. */
    private boolean on(Option<?> w, CodeScopes scopes) {
        return scopes == null ? w.on(program, settings) : CodeScopes.anywhere(w, settings);
    }

    /** Puts {@link #file}'s files on {@code host}'s disk. */
    void provideFiles(Machine machine, String host) {
        settings.files.forEach((path, content) ->
                machine.world.disks.provide(host, path, content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /** Starts {@link #snapshots}, if asked for. */
    void startSnapshots(Ctx main, Machine machine) {
        if (settings.snapshots != null) {
            machine.recorder.startSnapshots(main, settings.snapshots, settings.snapshotEvery);
        }
    }
}
