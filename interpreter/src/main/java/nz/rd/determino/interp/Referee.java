package nz.rd.determino.interp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.sched.Chooser;
import nz.rd.determino.interp.sched.Order;
import nz.rd.determino.interp.sched.Places;
import nz.rd.determino.interp.sched.Promises;
import nz.rd.determino.interp.sched.Recording;
import nz.rd.determino.interp.sched.Steered;
import nz.rd.determino.interp.sched.Trace;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/**
 * The way in. A program is a class with {@code static Object run()}; what it returns, as text, is the run's outcome.
 * One run follows a chooser; a search tries every list of choices.
 */
public final class Referee {
    /** One run: how it ended, the choices that give it again, what it printed, and which models it met. */
    public record Run(String outcome, int[] script, String out, Map<String, Integer> modelsMet, long steps, Ending ending) {}

    /** The ways a search has of leaving runs out, each with a switch of its own on the referee. */
    public enum LeavesOut {
        /** What follows a state the search has been in ({@link Referee#states}). */
        STATES_SEEN,
        /** Steps that commute with one tried before them ({@link Referee#sleepSets}). */
        SLEEP_SETS,
        /** No choice at a place that no run showed two threads to race on ({@link Referee#racedPlacesOnly}). */
        RACED_PLACES_ONLY,
        /** Which thread initializes a class of the JDK's, and that another waits for it ({@link Referee#jdkEarly}). */
        JDK_INITIALIZATION
    }

    /**
     * A search's answer: each outcome with one script that gives it; how many runs; whether every list of choices was
     * tried, but for those that {@code leftOut} leaves out. None there: the plain search.
     *
     * <p>{@code notModelled}: what a run met that the machine has no model of (the first such, if several), or null.
     * Such a run ends there, by name, and is among the outcomes as "not modelled: ...", with the script that leads
     * to it. It is no failure of the program's. The search goes on with the other schedules, whose outcomes are
     * true as far as they go, but it is never {@code exhaustive}: what the program does behind that point is not
     * known, so neither "every schedule" nor "nothing else found" can be said.
     */
    public record Search(Map<String, int[]> outcomes, int runs, boolean exhaustive, List<String> loudPlaces, java.util.Set<LeavesOut> leftOut,
                         String notModelled) {
        public Search(Map<String, int[]> outcomes, int runs, boolean exhaustive, List<String> loudPlaces, java.util.Set<LeavesOut> leftOut) {
            this(outcomes, runs, exhaustive, loudPlaces, leftOut, null);
        }

        @Override
        public String toString() {
            if (notModelled != null) {
                return outcomes.keySet() + " (" + runs + " runs, some of which met what the machine has no model of: " + notModelled
                    + "; what the program does behind that is not known)";
            }
            if (!exhaustive) {
                return outcomes.keySet() + " (not every schedule, stopped at " + runs + " runs)";
            }
            // "Every schedule" without more is only said by the search that leaves nothing out.
            String but = leftOut.isEmpty() ? "" : " but those left out by " + leftOut.toString().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
            return outcomes.keySet() + " (every schedule" + but + ": " + runs + " runs)";
        }
    }

    /** The outcome of choices that are no run of the model: a thread promised a store and then could not make it. */
    public static final String NO_RUN = "no run: the processor went on with a value that its load did not then read";

    private final Platform platform;
    /** For checking the search's rule for promises against a search without it. */
    /**
     * Whether a search goes by states seen (vm.SeenStates) and not by sleep sets: -Dinterp.search=states. A memory
     * that cannot say its state (the views models) is searched with sleep sets all the same.
     */
    public boolean states = "states".equals(System.getProperty("interp.search"));

    /**
     * The ways a search leaves runs out, each with a switch of its own, so that a search with one of them off (or
     * all) can be run beside the usual one and their outcomes compared. All on by default.
     * <ul>
     * <li>{@link #states} (above): a run that comes to a state already seen is cut. Off by default.
     * <li>{@code sleepSets}: a step that would only repeat a run already made is not taken. {@code -Dinterp.sleepsets=off}.
     * <li>{@code racedPlacesOnly}: only accesses to places some run showed two threads to touch are steps of the
     *     schedule. {@code -Dinterp.places=all} makes every access one. (With it off, the compiler's choices are
     *     asked at every place too: jit.Knows asks only at places raced on.)
     * <li>{@code jdkEarly}: a class of the JDK's that a run initializes while threads run is initialized before the
     *     first thread starts, from the search's next round on (sched.Places.early); so which thread initializes it,
     *     and that another waits for it, is left out. The program's own classes are not. A class whose initializer
     *     meets what the program does before it uses the class is not taken early (vm.EarlyWatch): the thread that
     *     first uses it initializes it there, as one step, so which thread does is tried for it, and what the others
     *     do meanwhile is left out. {@code -Dinterp.jdkEarly=false}.
     * </ul>
     * With all off ({@link #plain()}, {@code -Dinterp.search=plain}) a search is every choice at every access: for
     * very small programs only. {@link Search#leftOut} says which were on.
     */
    public boolean sleepSets = !"off".equals(System.getProperty("interp.sleepsets"));
    public boolean racedPlacesOnly = !"all".equals(System.getProperty("interp.places"));
    public boolean jdkEarly = !"false".equals(System.getProperty("interp.jdkEarly"));
    /**
     * Waits that end within this many nanoseconds of the first end with it ({@code Machine.timePasses}):
     * -Dinterp.wakeSlack. 0: only those that end at the same moment.
     */
    public long wakeSlack = Long.getLong("interp.wakeSlack", 0);
    /** Of the last search by states: how many digests were taken, the time they took, and how many states were seen. */
    public long digests, digestNanos, statesSeen;
    public boolean promiseAnywhere = Boolean.getBoolean("interp.promiseAnywhere");
    private final ClassSource source;
    /** What may happen in a run besides the program's steps. */
    public World world = World.parse(System.getProperty("interp.world"));
    /** How many branches on unfinished loads each thread may predict in a run: a bound on the search (see vm.Interp.settled). */
    public int predictions = Integer.getInteger("interp.predictions", 1);
    /** Whether compiled code uses what its compiler knows: "choice", "always" or "never" (see jit.Knows). */
    public String compile = System.getProperty("interp.compile", "choice");

    /** What the program's method is given: see {@link Machine#arguments}. */
    public List<Object> arguments = List.of();

    /** Gives somebody who looks on at a run of a search, a new one for each run: see {@link Machine.Watch}. */
    public java.util.function.Supplier<Machine.Watch> watch;

    /** Somebody who has a word before the search has: see {@link Steered}. {@code stopsEverywhere}: as {@link Machine#stopsEverywhere}. */
    public record Script(Steered.Driver driver, Machine.Watch watch, java.util.function.IntPredicate stopsEverywhere) {}

    /** The script of the next run of a search; null: none. */
    public java.util.function.Supplier<Script> script;

    /** Bounds on a search with all its rounds together, for whoever pays for the time: runs, and nanoseconds. Looked at between two runs. */
    public int maxAllRuns = Integer.MAX_VALUE;
    public long maxNanos = Long.MAX_VALUE;
    /** Of the last search: the runs of all its rounds, and how often it started again since a run had shown one more place that threads race on. */
    public int allRuns, startedAgain;
    /**
     * Of the last search: the JDK's classes that were not initialized early because the program met what their
     * initializers touch (vm.EarlyWatch). For whoever wonders where a search's runs went: which thread initializes
     * each of these was tried.
     */
    public List<String> notEarly = List.of();
    /** Of all the runs of the last search, those that were none of a depth-first search's; and in which run each outcome was first met. */
    public int otherRuns;
    /** How many of those were cut at a bound on their steps; they count for no outcome. */
    public int otherRunsCut;
    /**
     * The steps after which such a run is cut. Where threads go round for ever depth first comes back to a state and leaves; a random
     * order goes round to its bound each time, and with that of the others a search of such a program took minutes.
     */
    private static final long OTHER_RUNS_TURNS = 20_000;
    public Map<String, Integer> firstIn = Map.of();
    /** Whether the last search stopped since it had nothing left to try, though some of its runs may have been cut on their way. */
    public boolean nothingLeft;
    /** Whether the last search left out what follows a state it had been in: asked for by {@link #states}, and not possible in every world. */
    public boolean wasByStates;
    /** The search: {@link nz.rd.determino.interp.sched.DepthFirst} unless told otherwise. A new one each time, as it remembers its runs. */
    public java.util.function.Supplier<Order> order = nz.rd.determino.interp.sched.DepthFirst::new;
    /** A run is cut after so many bytecodes, or so many scheduled steps. */
    public long maxSteps = 200_000_000L;
    public long maxTurns = Long.MAX_VALUE;
    /** See {@link Machine#countingTurns}: to be more where every place is a stop and a run may take long. */
    public long countingTurns = 10_000;

    /** Of the last search, on the sequential machine: what the program's threads share without volatile, lock, start or join between them. */
    public java.util.Set<String> unordered = new java.util.TreeSet<>();
    /** Where the program was when a run last met something without a model; null: nowhere in its own code. */
    public Look.At notModelledAt;
    /** Of the last search: how many of its runs had each outcome. */
    public Map<String, Integer> counts = new TreeMap<>();
    /** Of the last search: how the runs with each outcome ended. */
    public Map<String, Ending> endings = new TreeMap<>();
    /** Of the last search: for each outcome the shortest run that had it. A script of a search can't be given to {@link #replay(String, int[])}. */
    public Map<String, Recording> recordings = new TreeMap<>();

    public Referee(Platform platform, ClassSource source) {
        this.platform = platform;
        this.source = source;
        if ("plain".equals(System.getProperty("interp.search"))) {
            plain();
        }
    }

    /**
     * Turns off every way of leaving runs out. What such a search finds is what the others are held against
     * (PlainSearchTest). It is for programs of a few steps: every access is a step, and every order of the steps is
     * a run.
     */
    public Referee plain() {
        states = sleepSets = racedPlacesOnly = jdkEarly = false;
        return this;
    }

    /**
     * A random run from a seed. A run in which a processor's guess turns out wrong is no run of the program (a real
     * processor does that work again): the next seed after it is taken, up to a hundred times.
     */
    public Run random(String className, long seed) {
        Run r = null;
        for (int i = 0; i < 100; i++) {
            r = run(className, new int[0], Chooser.random(seed + i * 0x9E3779B97F4A7C15L), Places.ALL_LOUD, 8);
            if (!NO_RUN.equals(r.outcome())) {
                break;
            }
        }
        return r;
    }

    public Run run(String className, Chooser chooser) {
        return run(className, new int[0], chooser, Places.ALL_LOUD);
    }

    /** The run that these choices give; past their end, the first choice each time. */
    public Run replay(String className, int[] script) {
        return run(className, script, Chooser.FIRST, Places.ALL_LOUD);
    }

    /** The run of a search, made again. Throws {@link Recording.Mismatch} where it differs. */
    public Run replay(String className, Recording recording) {
        return make(className, recording, recording.follow(), null).run();
    }

    /** A run and what makes it again. */
    public record Made(Run run, Recording recording, Look.At notModelledAt) {
        public Made(Run run, Recording recording) {
            this(run, recording, null);
        }
    }

    /** The recorded run up to its step {@code step}, option {@code pick} there, and from then on each goes on as long as it can. */
    public Made fork(String className, Recording recording, int step, int pick) {
        return fork(className, recording, step, pick, null);
    }

    /** The same, with somebody looking on. */
    public Made fork(String className, Recording recording, int step, int pick, Machine.Watch by) {
        if (step < 0 || step > recording.steps()) {
            throw new IllegalArgumentException("no step " + step + ": the run has " + recording.steps());
        }
        return make(className, recording, recording.leave(step, pick), by);
    }

    /** The recorded run up to its step {@code step}; from there {@code then} chooses, and {@code by} looks on (null: nobody). */
    public Made steer(String className, Recording recording, int step, Chooser then, Machine.Watch by) {
        return make(className, recording, recording.leave(step, then), by);
    }

    /** The run in which each thread goes as far as it can before the next. */
    public Made first(String className) {
        return fork(className, Recording.EMPTY, 0, 0);
    }

    /** The recorded run once more with somebody looking on, who may end it. */
    public Run watched(String className, Recording recording, Machine.Watch by) {
        return make(className, recording, recording.follow(), by).run();
    }

    private Made make(String className, Recording recording, Recording.Follow follow, Machine.Watch by) {
        Machine vm = new Machine(platform, source, follow, recording.places());
        vm.world = world;
        vm.predictions = predictions;
        vm.compile = compile;
        vm.wakeSlack = wakeSlack;
        vm.promises = recording.promises();
        vm.promiseAnywhere = promiseAnywhere;
        vm.watch = by;
        vm.everyOffer = true;
        vm.arguments = arguments;
        vm.maxSteps = maxSteps;
        vm.maxTurns = maxTurns;
        vm.countingTurns = countingTurns;
        Run r = ended(className, vm, new int[0]);
        if (r.ending() != Ending.LEFT) {
            follow.ended();
        }
        return new Made(r, follow.recording(), r.ending() == Ending.NOT_MODELLED ? notModelledAt : null);
    }

    private Run run(String className, int[] script, Chooser then, Places places) {
        return run(className, script, then, places, 0);
    }

    private Run run(String className, int[] script, Chooser then, Places places, int lateOneIn) {
        Trace trace = new Trace(script, then);
        Machine vm = new Machine(platform, source, trace, places);
        vm.mem.mostlyFinishWhenReached(lateOneIn);
        vm.world = world;
        vm.predictions = predictions;
        vm.compile = compile;
        vm.arguments = arguments; // as a search and a recording's run have them: one run was left without
        vm.maxSteps = maxSteps;
        vm.maxTurns = maxTurns;
        vm.countingTurns = countingTurns;
        vm.wakeSlack = wakeSlack;
        Run r = ended(className, vm, null);
        return new Run(r.outcome(), trace.script(), r.out(), r.modelsMet(), r.steps(), r.ending());
    }

    private Run ended(String className, Machine vm, int[] script) {
        Came came = runs(className, vm);
        return new Run(came.outcome, script, vm.stdout.toString(), vm.modelsMet, vm.steps, came.ending);
    }

    private record Came(Ending ending, String outcome) {}

    private Came runs(String className, Machine vm) {
        try {
            return came(vm, vm.run(entryClass(className), entryMethod(className), entryDescriptor(className)), className);
        } catch (Unmodelled e) {
            notModelledAt = Look.inHand(vm);
            return new Came(Ending.NOT_MODELLED, e.getMessage());
        } catch (Machine.StepLimit e) {
            return new Came(Ending.CUT, "cut: " + e.getMessage());
        } catch (Machine.Spins | Recording.Round e) {
            return new Came(Ending.SPINS, GOES_ROUND);
        } catch (nz.rd.determino.interp.sched.Sleep.Redundant e) {
            return new Came(Ending.NO_RUN, NO_RUN);
        } catch (Machine.Ended e) {
            return new Came(Ending.LEFT, e.getMessage());
        }
    }

    /** What a run came to, in words. After a power failure it is what the machine started next came to. */
    private static Came came(Machine vm, Machine.Result r, String program) {
        Machine last = vm;
        while (last.after != null) {
            last = last.after;
            vm.stdout.append(last.stdout);
        }
        if (last.crashed) {
            return new Came(Ending.CRASHED, "crashed");
        }
        boolean threw = r.uncaught() != null, stuck = !r.stuck().isEmpty();
        Ending ending = threw && stuck ? Ending.THREW_AND_STUCK : threw ? Ending.THREW : stuck ? Ending.STUCK : Ending.RETURNED;
        String o = (threw ? "throws " + r.uncaught() : "") + (threw && stuck ? "; " : "") + (stuck ? "stuck: " + r.stuck() : "") + (threw || stuck ? "" : text(last, r.value(), last == vm ? entryMethod(program) + (entryDescriptor(program) == null ? "(" : entryDescriptor(program)) : "recover(", last.klass(entryClass(program))));
        return new Came(ending, vm.after != null ? "crashed: " + o : o);
    }

    private static final java.util.Set<String> BOXES = java.util.Set.of("java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte", "java/lang/Character",
            "java/lang/Boolean", "java/lang/Float", "java/lang/Double");

    private static String text(Machine vm, Object v, String method, nz.rd.determino.interp.vm.Klass of) {
        if (v instanceof Integer i && of.gives(method, "Z")) { // the machine has an int for both
            return String.valueOf(i != 0);
        }
        if (v instanceof Integer i && of.gives(method, "C")) {
            return String.valueOf((char) (int) i);
        }
        if (v instanceof nz.rd.determino.interp.vm.Obj o && o.klass.name.equals("java/lang/String")) {
            return vm.hostString(o);
        }
        if (v instanceof nz.rd.determino.interp.vm.Obj o && BOXES.contains(o.klass.name)) {
            Object raw = vm.getField(o, "value");
            return o.klass.name.endsWith("Boolean") ? String.valueOf(raw.equals(1)) : o.klass.name.endsWith("Character") ? String.valueOf((char) (int) raw) : String.valueOf(raw);
        }
        return String.valueOf(v);
    }

    /**
     * Every outcome that {@link #order} comes to; each run starts from the beginning. This loop is no search's own: it holds the bounds and
     * keeps the outcomes, and starts over where a run shows that there are more choices than were known. Stops at
     * {@code maxRuns}, and then says so: outcomes not found within the bound are not thereby impossible.
     */
    public Search search(String className, int maxRuns) {
        Places places = new Places();
        places.everywhere = !racedPlacesOnly;
        places.jdkEarly = jdkEarly;
        Promises promises = new Promises();
        boolean marked = false; // the program marks the stretch to search: found out in the first run
        Order order = this.order.get();
        boolean byStates = order.depthFirst() && states && !world.eventful() && nz.rd.determino.interp.cpu.Memory.of(platform.arch(), Chooser.FIRST).hasState();
        java.util.Set<LeavesOut> leftOut = java.util.EnumSet.noneOf(LeavesOut.class);
        if (byStates || (sleepSets && order.depthFirst())) {
            leftOut.add(byStates ? LeavesOut.STATES_SEEN : LeavesOut.SLEEP_SETS);
        }
        if (racedPlacesOnly) {
            leftOut.add(LeavesOut.RACED_PLACES_ONLY);
        }
        if (jdkEarly) {
            leftOut.add(LeavesOut.JDK_INITIALIZATION);
        }
        digests = digestNanos = statesSeen = 0;
        unordered = new java.util.TreeSet<>();
        allRuns = startedAgain = otherRuns = otherRunsCut = 0;
        firstIn = new TreeMap<>();
        wasByStates = byStates;
        long began = System.nanoTime();
        Map<String, int[]> outcomesBefore = new TreeMap<>(); // of the rounds given up: what they found is found
        Map<String, Recording> recordingsBefore = new TreeMap<>();
        Map<String, Integer> countsBefore = new TreeMap<>();
        Map<String, Ending> endingsBefore = new TreeMap<>();
        while (true) {
            // Forgotten on each going round: a place newly found loud changes which steps there are.
            nz.rd.determino.interp.vm.SeenStates seen = byStates ? new nz.rd.determino.interp.vm.SeenStates() : null;
            Map<String, int[]> outcomes = new TreeMap<>();
            recordings = new TreeMap<>();
            counts = new TreeMap<>();
            endings = new TreeMap<>();
            int runs = 0;
            boolean exhaustive = true;
            boolean again = false;
            String notModelled = null;
            while (true) {
                Chooser chooser = order.next();
                if (chooser == null) {
                    exhaustive = order.canHaveAll();
                    break;
                }
                if (runs == maxRuns || allRuns >= maxAllRuns || System.nanoTime() - began > maxNanos) {
                    exhaustive = false;
                    break;
                }
                boolean deeply = order.depthFirst(); // else what was tried before this run says nothing of what follows it, nor this run of those after it
                places.runStarts();
                Trace trace = new Trace(new int[0], chooser, !marked);
                Script script = this.script == null ? null : this.script.get();
                Machine vm = machine(script == null ? trace : new Steered(script.driver, trace), places, promises, script);
                vm.watch = Machine.Watch.both(vm.watch, watch == null ? null : watch.get());
                vm.stopsEverywhere = script == null ? null : script.stopsEverywhere;
                if (!deeply && order.canHaveAll()) {
                    vm.maxTurns = Math.min(maxTurns, OTHER_RUNS_TURNS);
                }
                vm.seen = deeply || seen == null ? seen : nz.rd.determino.interp.vm.SeenStates.ofStretches();
                vm.sleepSets = sleepSets && deeply;
                if (seen != null && deeply) {
                    seen.runStarts(trace);
                }
                places.askedAreLoud = false;
                Came came = runs(className, vm);
                unordered.addAll(vm.unordered);
                String outcome = came.ending == Ending.NO_RUN ? null : came.outcome;
                if (seen != null && deeply) {
                    seen.runEnded();
                }
                runs++;
                allRuns++;
                otherRuns += deeply ? 0 : 1;
                if (Boolean.getBoolean("interp.runs")) {
                    System.out.println(vm.debug);
                    System.out.println(outcome + " " + trace.made().stream().map(c -> c.picked() + "/" + c.of()).toList() + " loud " + places.names().size());
                }
                if (came.ending == Ending.NOT_MODELLED && notModelled == null) {
                    notModelled = came.outcome.startsWith("not modelled: ") ? came.outcome.substring(14) : came.outcome;
                }
                // A place found loud (or what else Places finds out: a class of the JDK's to initialize early, a
                // thread that interns), or a store first seen (it may be promised in other runs): the search goes round again.
                if (places.foundNewAndReset() | promises.foundNewAndReset() | (!marked && (marked = trace.marked()))) {
                    again = true;
                    order.startOver();
                    break;
                }
                if (!deeply && order.canHaveAll() && came.ending == Ending.CUT) {
                    // A random order may go round for long: whether something can go on for ever is for the depth-first runs to say, which have it too.
                    otherRunsCut++;
                } else if (came.ending == Ending.SPINS) {
                    if (outcomes.containsKey(GOES_ROUND)) {
                        counts.merge(GOES_ROUND, 1, Integer::sum);
                    } else {
                        goesRound(className, trace.script(), places, promises, marked, outcomes);
                    }
                } else if (outcome != null) {
                    outcomes.putIfAbsent(outcome, trace.script());
                    counts.merge(outcome, 1, Integer::sum);
                    firstIn.putIfAbsent(outcome, allRuns);
                    endings.merge(outcome, came.ending, (a, b) -> a == Ending.RETURNED ? b : a); // a program may return the words "stuck: ..."
                    if (!recordings.containsKey(outcome) || trace.taken().size() < recordings.get(outcome).taken().size()) {
                        recordings.put(outcome, new Recording(trace.taken(), places.fixed(), promises.fixed(), !marked));
                    }
                }
                order.ended(trace.made().stream().filter(c -> c.of() > 1).toList());
            }
            if (seen != null) {
                digests += seen.digests;
                digestNanos += seen.nanos;
                statesSeen = seen.size();
            }
            if (again) {
                startedAgain++;
                outcomes.forEach(outcomesBefore::putIfAbsent);
                recordings.forEach(recordingsBefore::putIfAbsent);
                counts.forEach(countsBefore::putIfAbsent);
                endings.forEach(endingsBefore::putIfAbsent);
            } else {
                int[] round = exhaustive && seen != null && !outcomes.containsKey(GOES_ROUND) ? seen.neverEnds() : null;
                if (round != null) {
                    goesRound(className, round, places, promises, marked, outcomes);
                }
                nothingLeft = exhaustive;
                // What a cut run would have come to was not tried, nor what follows a state that a run met only then.
                exhaustive &= !endings.containsValue(Ending.CUT);
                if (!exhaustive) {
                    outcomesBefore.forEach(outcomes::putIfAbsent);
                    recordingsBefore.forEach(recordings::putIfAbsent);
                    countsBefore.forEach(counts::putIfAbsent);
                    endingsBefore.forEach(endings::putIfAbsent);
                }
                // A search with a run that met something without a model has not tried what lies behind it.
                notEarly = places.notEarly();
                return new Search(outcomes, runs, exhaustive && notModelled == null, List.copyOf(places.names()), java.util.Collections.unmodifiableSet(leftOut), notModelled);
            }
        }
    }

    /**
     * The outcome of a program that can come to a state from which no schedule ends: with several threads that go round
     * (vm.SeenStates.neverEnds), or with one (vm.Machine.Spins). It says what was searched and no more: within the model,
     * with nothing coming from outside, and only when the search had every state. It is not a claim about a real machine
     * for ever.
     */
    public static final String GOES_ROUND = "no end from some state: the search had every order of steps from it and none ends";

    /** A machine for a run of a search. */
    private Machine machine(Chooser chooser, Places places, Promises promises, Script script) {
        Machine vm = new Machine(platform, source, chooser, places);
        vm.world = world;
        vm.predictions = predictions;
        vm.compile = compile;
        vm.wakeSlack = wakeSlack;
        vm.arguments = arguments;
        vm.maxSteps = maxSteps;
        vm.maxTurns = maxTurns;
        vm.countingTurns = countingTurns;
        vm.promises = promises;
        vm.promiseAnywhere = promiseAnywhere;
        vm.watch = script == null ? null : script.watch;
        vm.everyOffer = script != null;
        return vm;
    }

    /**
     * The run to a state from which nothing that was tried ends, and from there once round; no outcome if it doesn't come round.
     * The recording's last line says where the circle begins, so that the run made again ends there too.
     */
    private void goesRound(String className, int[] to, Places places, Promises promises, boolean marked, Map<String, int[]> outcomes) {
        nz.rd.determino.interp.vm.Circle circle = new nz.rd.determino.interp.vm.Circle(to, !marked);
        Script script = this.script == null ? null : this.script.get();
        Machine vm = machine(script == null ? circle : new Steered(script.driver, circle), places.fixed(), promises, script);
        circle.vm = vm;
        runs(className, vm);
        if (circle.from() < 0) {
            return; // not shown to go round: a state may also have no way to an end since what followed it was no run of the program
        }
        List<Recording.Taken> taken = new ArrayList<>(circle.trace().taken());
        taken.add(Recording.Taken.round(circle.from()));
        outcomes.put(GOES_ROUND, circle.trace().script());
        counts.merge(GOES_ROUND, 1, Integer::sum);
        firstIn.putIfAbsent(GOES_ROUND, allRuns);
        endings.put(GOES_ROUND, Ending.SPINS);
        recordings.put(GOES_ROUND, new Recording(List.copyOf(taken), places.fixed(), promises.fixed(), !marked));
    }

    public static List<String> describe(Run r) {
        List<String> lines = new ArrayList<>();
        lines.add("outcome: " + r.outcome());
        lines.add("script: " + java.util.Arrays.toString(r.script()));
        return lines;
    }

    /** A program is {@code Class} (its {@code run()}) or {@code Class#method}: a static method without parameters. */
    private static String entryClass(String program) {
        return (program.contains("#") ? program.substring(0, program.indexOf('#')) : program).replace('.', '/');
    }

    private static String entryMethod(String program) {
        String m = program.contains("#") ? program.substring(program.indexOf('#') + 1) : "run";
        return m.contains("(") ? m.substring(0, m.indexOf('(')) : m;
    }

    /** {@code Class#method(I)V} names one method of several, and may have parameters: see {@link #arguments}. */
    private static String entryDescriptor(String program) {
        return program.contains("(") ? program.substring(program.indexOf('(')) : null;
    }
}
