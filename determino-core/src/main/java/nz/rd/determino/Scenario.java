package nz.rd.determino;

import nz.rd.determino.internal.engine.Body;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Explorer;
import nz.rd.determino.internal.sandbox.Machine;
import nz.rd.determino.internal.sandbox.Nodes;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.internal.sandbox.Sites;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;

/**
 * A program and the world it runs in. Immutable, and good for any number of runs: its classes are rewritten once,
 * and each run has its own statics (an earlier run's classes with their statics set back, or classes defined afresh).
 *
 * <p>A run is a series of steps (a field read or write, a lock, a park, a sleep...) taken one at a time, and an
 * {@link Oracle} chooses at each point where more than one thing could happen next. Option 0 at each choice is the
 * <em>usual</em> one: the running thread runs on until it blocks or ends, then the oldest thread that can run; a store
 * reaches memory at once; every read sees the latest write; time passes only when no thread can run; nothing fails.
 * Any other option is a <em>departure</em>. A run's departures are its {@link Schedule}, which replays it.
 *
 * <pre>{@code
 * Scenario s = Scenario.main(RacyCounter.class).edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.X86_64);
 * Outcome usual = s.run(Oracle.usual());
 * SearchResult all = s.explore(2, Reduction.NEEDED_DEPARTURES);
 * s.run(Oracle.replay(all.schedules().get("199"), false));   // that run again
 * }</pre>
 */
public final class Scenario extends Sandbox<Scenario> {
    final String className;
    final String method;
    final Object[] args;
    /** The program's sites, for tests. */
    final Sites sites;

    private Scenario(String className, String method, Object[] args, Program program, Settings settings) {
        super(program, settings);
        this.className = className;
        this.method = method;
        this.args = args;
        this.sites = program.sites;
    }

    @Override
    Scenario copy(Program program, Settings settings) {
        return new Scenario(className, method, args, program, settings);
    }

    /**
     * A static method of a class on the caller's class path, run under the edition and memory model the build's
     * properties give ({@code -Ddetermino.edition}, {@code -Ddetermino.memoryModel}), else {@link Edition#LATEST}'s;
     * with {@code -Ddetermino.edition=required} a run is refused until an edition is chosen ({@link #edition}). The class is loaded afresh inside each run
     * (its own statics); {@code args} are plain data, copied in. Fails at once if the class has no such method, or
     * more than one with that many parameters.
     */
    public static Scenario of(Class<?> hostClass, String method, Object... args) {
        java.util.Objects.requireNonNull(args, "args: the method's arguments, none as an empty array");
        entryPoint(hostClass, method, args.length);
        return new Scenario(
                        hostClass.getName(),
                        method,
                        args.clone(),
                        Program.shared(
                                hostClass.getClassLoader(),
                                nz.rd.determino.internal.sandbox.Rewriting.NONE,
                                java.util.List.of(hostClass.getName(), method)),
                        Settings.defaults())
                .fromBuild();
    }

    /** Checks that {@code c} (or a superclass) has exactly one method called {@code name} with {@code arity} parameters. */
    static void entryPoint(Class<?> c, String name, int arity) {
        java.util.List<java.util.List<Class<?>>> found = new java.util.ArrayList<>();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                java.util.List<Class<?>> params = java.util.List.of(m.getParameterTypes());
                if (m.getName().equals(name)
                        && m.getParameterCount() == arity
                        && !m.isBridge()
                        && !found.contains(params)) {
                    found.add(params); // An override of one already found is the same entry point.
                }
            }
        }
        if (found.isEmpty()) {
            throw new IllegalArgumentException(
                    c.getName() + " has no method " + name + " with " + arity + " parameter(s)");
        }
        if (found.size() > 1) {
            throw new IllegalArgumentException(c.getName() + "." + name + " has " + found.size() + " overloads with "
                    + arity + " parameter(s): rename one, or wrap the one you mean in a method of its own");
        }
    }

    /**
     * A static method of a class that {@code loader} loads (a class path of the caller's choosing: the CLI's). As
     * {@link #of(Class, String, Object...)}, the class is loaded now, not initialised, and the scenario fails at once if
     * the loader has no such class, or the class has no such method or more than one with that many parameters (a
     * program without a {@code main(String[])} is refused here, not run to a {@code NoSuchMethodException}).
     */
    public static Scenario of(ClassLoader loader, String className, String method, Object... args) {
        java.util.Objects.requireNonNull(args, "args: the method's arguments, none as an empty array");
        Class<?> c;
        try {
            c = Class.forName(className, false, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("no class " + className + " that the loader loads", e);
        }
        entryPoint(c, method, args.length);
        return new Scenario(
                        className,
                        method,
                        args.clone(),
                        Program.shared(
                                loader,
                                nz.rd.determino.internal.sandbox.Rewriting.NONE,
                                java.util.List.of(className, method)),
                        Settings.defaults())
                .fromBuild();
    }

    /** A class's {@code main(String[])}, given {@code args}: {@code of(mainClass, "main", (Object) args)}. */
    public static Scenario main(Class<?> mainClass, String... args) {
        return of(mainClass, "main", (Object) args.clone());
    }

    /** As {@link #main(Class, String...)}, for a class that {@code loader} loads. */
    public static Scenario main(ClassLoader loader, String className, String... args) {
        return of(loader, className, "main", (Object) args.clone());
    }

    /**
     * One run, {@code oracle} making every choice. A run that stalls at the step limit is recovered, unless
     * {@link #strictStalls}: its outcome may then rest on an assumption, which its label says.
     * <p>
     * Under a model with load buffering (the edition's or {@code loadBuffering()}), a run in which a read was
     * promised a value that no other thread then stored is discarded and ends {@code PRUNED}: it is no outcome of the
     * program, and a caller counting outcomes skips it. {@link #explore} and the test harnesses already do.
     */
    public Outcome run(Oracle oracle) {
        if (oracle instanceof Script script) {
            return run(script); // A script needs the clock, and time that passes while it holds a thread.
        }
        Outcome o = recovered(Engine.run(body(), config(oracle)), this::bodyUnder);
        return program.verifyReuse(o, () -> replay(o.schedule())); // Classes reused: checked now and then.
    }

    /** The program as the engine runs it under {@code s} (this scenario's settings with more rules: stall recovery). */
    private Body bodyUnder(Settings s) {
        return with(program, s).body();
    }

    /**
     * One run, driven from the caller's thread: returned waiting at its first choice, or ended. It stops at each
     * choice. See {@link nz.rd.determino.run.Stepper}.
     */
    public nz.rd.determino.run.Stepper start() {
        return nz.rd.determino.internal.engine.Making.it().stepper(body(), config(Oracle.usual()), false);
    }

    /** As {@link #start()}, stopping before every step, not only at choices. */
    public nz.rd.determino.run.Stepper startAtEveryStep() {
        return nz.rd.determino.internal.engine.Making.it().stepper(body(), config(Oracle.usual()), true);
    }

    /**
     * One run, driven by a script, with {@link #busyTime()} on: the schedule's options say so, and a replay of it
     * turns it on too.
     */
    public Outcome run(Script script) {
        // A thread the script holds is waiting, as far as time goes: the clock is offered while threads could run,
        // and the script takes it only when every thread it doesn't hold can't step.
        Scenario under = busyTime(true);
        Body body = under.body();
        script.claim();
        nz.rd.determino.internal.engine.Config c = under.config(script).listening(script.listener());
        Outcome o = Engine.run(
                main -> {
                    script.clock(main.engine()::now);
                    body.run(main);
                },
                c.holding(script.holding(c.holding()))); // Its holdStores, with the run's own hold.
        script.ranAs(o);
        return o;
    }

    /**
     * The run a schedule describes, strictly: a departure that doesn't fit, or a departure or hold the run ends
     * without reaching, makes the outcome {@code DIVERGED}, saying which and what it was when recorded. A schedule recorded under other
     * options ({@link Schedule#options()} differs from {@link #describe()}, with the spins it assumed) still replays;
     * if it diverges, the detail says both, and {@link #optionsMismatch} says so either way.
     */
    public Outcome replay(Schedule schedule) {
        Scenario under = replayedUnder(schedule);
        Outcome o = Engine.run(under.body(), under.config(Oracle.replay(schedule, false)));
        if (!schedule.assumed().isEmpty()) {
            o = o.assuming(schedule.assumed());
        }
        return strict(schedule, o, under.describe());
    }

    /**
     * {@code failing} cut down to the departures the failure needs, by delta debugging over them: each candidate is
     * replayed as {@link #replay} replays (under the edition {@code failing} records), and kept while {@code fails}
     * still holds. Returns the shortest failing run found, with its {@link Outcome#schedule}: a local minimum, not
     * always the global one.
     *
     * @throws IllegalArgumentException if {@code failing} doesn't fail when replayed
     */
    public Outcome shrink(Schedule failing, java.util.function.Predicate<Outcome> fails) {
        return shrink(failing, fails, Integer.MAX_VALUE, null);
    }

    /** As {@link #shrink(Schedule, java.util.function.Predicate)}, for at most {@code maxRuns} runs and {@code maxTime} (null: no limit): the shortest found by then. */
    public Outcome shrink(
            Schedule failing, java.util.function.Predicate<Outcome> fails, int maxRuns, java.time.Duration maxTime) {
        Scenario under = replayedUnder(failing);
        return nz.rd.determino.internal.engine.Shrinker.shrink(
                        under.body(), failing, fails, c -> under.config(c.oracle()), maxRuns, maxTime)
                .outcome();
    }

    /**
     * Every run within {@code bound} departures of the usual one: each outcome found, by its label, with a schedule
     * that gives it. {@link SearchResult#complete()} says whether every such run was tried. {@link #search()} takes
     * a limit too, and more.
     */
    public SearchResult explore(int bound) {
        return search().bound(bound).run();
    }

    /** As {@link #explore(int)}, leaving out the runs that {@code reduction} says. */
    public SearchResult explore(int bound, Reduction reduction) {
        return explore(bound, reduction, Integer.MAX_VALUE);
    }

    /**
     * As {@link #explore(int, Reduction)}, stopping after {@code maxRuns} runs (then not complete). A run
     * that stalls at the step limit is recovered, unless {@link #strictStalls}: see {@link SearchResult#recovered}.
     */
    public SearchResult explore(int bound, Reduction reduction, int maxRuns) {
        return search().bound(bound).reduction(reduction).maxRuns(maxRuns).run();
    }

    /**
     * A search of this scenario's runs, to configure and run: its bound, a limit on runs or time, and a report of
     * progress while it runs.
     *
     * <pre>{@code
     * SearchResult r = scenario.search()
     *         .bound(2)
     *         .maxTime(Duration.ofSeconds(30))
     *         .onProgress(System.out::println)
     *         .run();
     * r.summary();   // "Searched every schedule with at most 2 departures from the usual order: 35 runs, 2 outcomes."
     * }</pre>
     *
     * A run that stalls at the step limit is recovered, unless {@link #strictStalls}: see
     * {@link SearchResult#recovered}. {@code .threads(4)} makes runs on four threads at once, with the same result
     * ({@link Search#threads}); a recording or a notes consumer is then shared by runs made at once.
     */
    public Search search() {
        return setup().search();
    }

    /** {@link #search}, with what only the engine's own callers set: each run's configuration, say. */
    Explorer.Setup setup() {
        return Explorer.of(body())
                .configure(this::configure)
                .check((made, again) -> program.verifyReuse(made, () -> again.apply(body())))
                .recovery(
                        settings.on(Option.STRICT_STALLS) ? null : stalled -> recover(stalled, this::bodyUnder, false));
    }

    @Override
    String entryClass() {
        return className;
    }

    /** The program as the engine runs it; {@link #config} has the rest of what this scenario says of a run. */
    Body body() {
        check();
        if (nz.rd.determino.internal.engine.Log.on()) {
            nz.rd.determino.internal.engine.Log.program(className + "." + method);
        }
        boolean fresh = Program.checking(); // A check of a run on reused classes (Program.verifyReuse).
        return main -> {
            Machine machine = machine(
                    main, java.util.Map.of("main", settings.properties), java.util.Map.of("main", settings.env), fresh);
            provideFiles(machine, "localhost");
            machine.world.nodes.enter(main, machine.world.nodes.boot("main", "localhost"));
            startSnapshots(main, machine);
            Nodes.invokeStatic(main, machine.world.nodes.node(main).loader, className, method, args);
            machine.drain(main);
        };
    }
}
