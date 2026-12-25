package nz.rd.determino;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.Referee;
import nz.rd.determino.interp.World;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.sched.Order;
import nz.rd.determino.interp.sched.Recording;
import nz.rd.determino.interp.vm.Machine;

/** What programs run on: a platform and a world. Classes are found where the program's own class loader finds them. */
public final class Setup {
    private final Platform platform;
    private final World world;
    private final String words;
    private final Set<Skips> without;
    /** Null: depth first, and where that stops at its bound, random orders for the rest. */
    private final Supplier<Order> order;
    private final List<String> script;
    /** Where every run of a search is brought first, or null. */
    private final UpTo upTo;

    Setup(Platform platform, String words) {
        this(platform, words, Set.of(), null, List.of(), null);
    }

    private Setup(Platform platform, String words, Set<Skips> without, Supplier<Order> order, List<String> script, UpTo upTo) {
        this.upTo = upTo;
        this.script = script;
        this.order = order;
        this.without = without;
        this.platform = platform;
        this.world = World.parse(words);
        this.words = words;
    }

    /**
     * With these of the world's imperfections, by words with commas between: {@code crash} (the power fails), {@code timeouts}
     * (a timed wait may end while others could run), {@code wakes} (a thread that waits or is parked may go on for no reason, as the API allows),
     * {@code collect}, {@code clockjump}, {@code failwrite} and {@code fulldisk}, {@code heap=bytes}; {@code crash=2} lets it happen twice.
     */
    public Setup with(String imperfections) {
        return new Setup(platform, imperfections, without, order, script, upTo);
    }

    /**
     * With a search that doesn't leave out these. Without {@link Skips#STATES_SEEN} a program that waits by going round, as the JDK's locks
     * do for a moment, may go round until the run is cut.
     */
    public Setup without(Skips... skips) {
        Set<Skips> all = new HashSet<>(without);
        all.addAll(List.of(skips));
        return new Setup(platform, words, Set.copyOf(all), order, script, upTo);
    }

    /**
     * With this search alone: one of {@link Orders}, or your own. Where none is named, a search goes depth first for nine tenths of its bound, and if
     * that wasn't all, the rest are random orders: depth first alone stays near where it began, and may miss what a few random ones meet.
     */
    public Setup by(Supplier<Order> order) {
        return new Setup(platform, words, without, order, script, upTo);
    }

    /**
     * With a script, as in {@link #run}, that every run of a search follows; the search tries what the script leaves open, before a
     * {@code "when ..."} and after the last. Before the script's end it leaves nothing out, so there keep what is open small. A run that can't
     * follow the script is given up, and counted; if none can, the search fails.
     */
    public Setup script(String... script) {
        return new Setup(platform, words, without, order, List.of(script), upTo);
    }

    /** For a search from a moment of a run: the platform and the world are the run's. */
    Setup upTo(UpTo there, String... script) {
        return new Setup(platform, words, without, order, List.of(script), there);
    }

    /** What was changed from outside in every run of a search with this. */
    List<Put> changes() {
        return upTo == null ? List.of() : upTo.placed();
    }

    /** With the plain search, which leaves nothing out and is what the others are held against. Only for the smallest programs: it takes very many runs. */
    public Setup plainly() {
        return without(Skips.values());
    }

    /**
     * One run. Without a script each thread goes as far as it can before the next. A script says who goes how far:
     * {@code "Ann to Till.java:8"} (until she stands before a step at that line), {@code "Ann to checked"} (a {@link Determino#mark}),
     * {@code "Ann to Till.pay"}, {@code "Ann to the write of Till.balance"}, {@code "Bob to end"}, {@code "Ann 2"} (two steps);
     * the others go on only while the thread isn't there yet, and what can't be followed fails and says why. The world has its parts too:
     * {@code "time passes"}, {@code "the power fails"}, as far as {@link #with} lets it. And {@code "when Ann passes checked"} or
     * {@code "when it has printed ready"}: until then nothing is said.
     */
    public Run run(Program program, String... script) {
        return run(Code.of(program), script);
    }

    Run run(Code code, String... script) {
        return run(code, Recording.EMPTY, 0, List.of(), script);
    }

    Run run(Code code, Recording upTo, int step, List<Put> puts, String... script) {
        List<String> all = new ArrayList<>(upTo == Recording.EMPTY ? this.script : List.of());
        all.addAll(List.of(script));
        Script s = new Script(all.toArray(String[]::new));
        Log log = Log.ofRun(code.name());
        try {
            Referee.Made made = referee(code).steer(code.entry(), upTo, step, Script.alone(s), log == null ? Put.before(puts, s) : log.nextRun(Put.before(puts, s)));
            s.followedToTheEnd();
            Run run = new Run(this, code, made, puts);
            if (log != null) {
                log.runEnds(run);
            }
            return run;
        } catch (RuntimeException | Error e) {
            if (log != null) {
                log.fails(e);
            }
            throw e;
        }
    }

    /**
     * Every run there is, up to {@code maxRuns} (see {@link #by}), less those that the search takes for others over again: see {@link Skips}.
     */
    public Search search(Program program, int maxRuns) {
        return search(program, maxRuns, NO_LIMIT);
    }

    /** The same, and it stops as well at the first run's end after {@code most} has gone by. What it finds may then differ from one time to the next. */
    public Search search(Program program, int maxRuns, Duration most) {
        return search(Code.of(program), maxRuns, most, null);
    }

    private static final Duration NO_LIMIT = Duration.ofDays(1000);

    Search search(Code code, int maxRuns) {
        return search(code, maxRuns, NO_LIMIT, null);
    }

    Search search(Code code, int maxRuns, Duration most, Supplier<Machine.Watch> watch) {
        if (order != null) {
            return search(code, maxRuns, most, watch, order);
        }
        int kept = maxRuns / 10;
        long began = System.nanoTime();
        Search first = search(code, maxRuns - kept, most.multipliedBy(9).dividedBy(10), watch, Orders.depthFirst());
        long left = most.toNanos() - (System.nanoTime() - began);
        return first.partOf(maxRuns, most, first.triedAll() || kept == 0 || left <= 0 ? null : search(code, kept, Duration.ofNanos(left), watch, Orders.randomWalk(1)));
    }

    private Search search(Code code, int maxRuns, Duration most, Supplier<Machine.Watch> watch, Supplier<Order> order) {
        Referee r = referee(code);
        Log log = Log.ofSearch(code.name(), r, order.get().name(), maxRuns);
        r.watch = log == null ? watch : () -> log.nextRun(watch == null ? null : watch.get());
        r.order = order;
        r.states = !without.contains(Skips.STATES_SEEN);
        r.sleepSets = !without.contains(Skips.ORDERS_OF_INDEPENDENT_STEPS);
        r.racedPlacesOnly = !without.contains(Skips.STOPS_AT_QUIET_PLACES);
        r.jdkEarly = !without.contains(Skips.WHO_INITIALIZES_THE_JDK);
        r.maxAllRuns = maxRuns;
        r.maxNanos = most.toNanos();
        List<Script> scripts = new ArrayList<>();
        if (!script.isEmpty() || upTo != null) {
            r.script = () -> {
                Script s = new Script(script.toArray(String[]::new)).ofMany();
                scripts.add(s);
                if (upTo == null) {
                    return new Referee.Script(s, s, s::stopsEverywhere);
                }
                UpTo.Once first = upTo.new Once(s);
                return new Referee.Script(first, first, first::stopsEverywhere);
            };
        }
        Referee.Search s = r.search(code.entry(), maxRuns);
        if (log != null) {
            log.searchEnds(r.allRuns, r.recordings.size(), r.nothingLeft);
        }
        long gaveUp = scripts.stream().filter(x -> x.gaveUp() != null).count(), waited = scripts.stream().filter(x -> x.gaveUp() == null && !x.over()).count();
        if (!script.isEmpty() && gaveUp + waited == scripts.size()) {
            Script furthest = scripts.stream().max(java.util.Comparator.comparingInt(Script::followed)).orElseThrow();
            throw new IllegalStateException(furthest.gaveUp() != null ? furthest.gaveUp() : "the script can't be followed: none of " + scripts.size() + " runs came to \"" + script.get(furthest.followed()) + "\"");
        }
        r.endings.forEach((outcome, ending) -> modelled(ending, outcome));
        Map<String, Search.Found> found = new TreeMap<>();
        r.recordings.forEach((o, run) -> found.put(o, new Search.Found(run, r.counts.get(o), r.endings.get(o))));
        List<Skips> skipped = new ArrayList<>(List.of(Skips.values()));
        skipped.removeAll(without);
        Order search = order.get();
        if (!search.depthFirst()) {
            skipped.remove(Skips.ORDERS_OF_INDEPENDENT_STEPS);
        }
        skipped.remove(r.wasByStates ? Skips.ORDERS_OF_INDEPENDENT_STEPS : Skips.STATES_SEEN);
        return new Search(this, search, code, maxRuns, most, found, s.runs(), r.allRuns, r.startedAgain, r.nothingLeft, skipped, leftOut(), followed(gaveUp, waited));
    }

    private String followed(long gaveUp, long waited) {
        String first = upTo == null ? "" : "Every run began as the run that was given, up to its " + upTo.words;
        return script.isEmpty() ? upTo == null ? null : first : (upTo == null ? "Every run" : first + ", and from there") + " followed the script \"" + String.join("\", \"", script) + "\""
                + (waited == 0 ? "" : "; " + waited + " ended before what it waits for") + (gaveUp == 0 ? "" : "; " + gaveUp + " could not, and were given up");
    }

    private List<String> leftOut() {
        List<String> out = new ArrayList<>();
        if (!world.slow()) {
            out.add("a timed wait that ends while others could still run (timeouts)");
        }
        if (world.powerFailures() == 0) {
            out.add("a power failure (crash)");
        }
        if (!world.collections()) {
            out.add("a collection at any point (collect)");
        }
        if (world.clockJumps() == 0) {
            out.add("the wall clock being set (clockjump)");
        }
        if (world.wakes() == 0) {
            out.add("a thread that wakes from a wait or a park for no reason (wakes)");
        }
        if (world.failedWrites() == 0) {
            out.add("a disk that refuses to write a file out (failwrite)");
        }
        if (!world.fullDisk()) {
            out.add("a full disk (fulldisk)");
        }
        return out;
    }

    /** A run that met something without a model says nothing of the program: it is no outcome, and fails here. */
    static void modelled(Ending ending, String outcome) {
        if (ending == Ending.NOT_MODELLED) {
            throw new UnsupportedOperationException(outcome);
        }
    }

    /** Bytecodes, of all threads together, the JDK's start-up included. */
    private static final long MAX_STEPS = 20_000_000;
    private static final long MAX_TURNS = 200_000;

    Referee referee(Code code) {
        int jdk = Runtime.version().feature();
        if (jdk != 21) {
            throw new IllegalStateException("the interpreter reads the running JDK's classes and is made for JDK 21; this is " + jdk);
        }
        Referee r = new Referee(platform, new ClassSource(file -> guests(code, file)));
        r.world = world;
        r.arguments = code.arguments();
        r.maxSteps = MAX_STEPS;
        r.maxTurns = MAX_TURNS;
        return r;
    }

    private static byte[] guests(Code code, String file) {
        if (file.equals("nz/rd/determino/Code.class")) { // needed for a run, and not for a Setup, which a test class may well keep in a field
            throw new UnsupportedOperationException("the program makes a run itself. If that is in a static field of the program's class,"
                    + " it is made again inside each run, which begins by initializing the class: put the field in a class of its own");
        }
        return code.file(file);
    }

    /** The platform and the world, as lines of a run's file. */
    List<String> lines() {
        return List.of("platform " + platform.arch() + " " + platform.vm() + " " + platform.tier() + " " + platform.jdk() + " " + platform.os(), "world " + words);
    }

    static Setup ofLines(String platform, String world) {
        String[] p = platform.split(" ");
        return new Setup(new Platform(Platform.Arch.valueOf(p[1]), Platform.Vm.valueOf(p[2]), Platform.Tier.valueOf(p[3]), Integer.parseInt(p[4]), Platform.Os.valueOf(p[5])),
                world.substring("world".length()).trim());
    }
}
