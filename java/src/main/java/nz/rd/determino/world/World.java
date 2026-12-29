package nz.rd.determino.world;

import java.lang.ref.Cleaner;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Machines and the network between them. The world is plain data, and nothing in it happens by itself: {@link #possibleSteps}
 * lists each step that can happen next, {@link #step} runs one, and {@link #run} runs many in a simple order. Threads
 * can share a world: each call has exclusive access.
 */
public final class World implements AutoCloseable {
    private static final Cleaner CLEANER = Cleaner.create();

    private final long number;
    private final Cleaner.Cleanable cleanable;

    public World() {
        this(Native.answer(0, "new"));
    }

    private World(List<String> made) {
        long number = Long.parseLong(made.get(0));
        this.number = number;
        this.cleanable = CLEANER.register(this, () -> Native.answer(number, "close"));
    }

    List<String> ask(String what, Object... words) {
        try {
            return Native.answer(number, what, words);
        } finally {
            java.lang.ref.Reference.reachabilityFence(this);
        }
    }

    boolean truth(String what, Object... words) {
        return Boolean.parseBoolean(ask(what, words).get(0));
    }

    /**
     * A machine for a program alongside the test: a class with a {@code main} method, including one inside the test's
     * class. It uses the test's own class path.
     */
    public Machine.Settings java(Class<?> main) {
        return java(System.getProperty("java.class.path"), main.getName());
    }

    /**
     * A machine for a Java program. {@code files} is a directory of class files, a JAR, or a class path of several
     * entries, as accepted by the {@code java} command.
     */
    public Machine.Settings java(String files, String main) {
        return new Machine.Settings(this, files, main);
    }

    /** A Linux machine with nothing running on it yet, for scripted processes: {@link Machine#scriptedProcess}. */
    public Machine machine(String name) {
        return new Machine(this, Integer.parseInt(ask("machine", name).get(0)));
    }

    public List<Machine> machines() {
        List<Machine> all = new ArrayList<>();
        for (int i = 0; i < Integer.parseInt(ask("machines").get(0)); i++) {
            all.add(new Machine(this, i));
        }
        return all;
    }

    /** The live threads across all machines. */
    public List<EmulatedThread> threads() {
        return ask("threads").stream().map(t -> new EmulatedThread(this, t)).toList();
    }

    /** Each step that can happen next, in the format accepted by {@link #step}. */
    public List<String> possibleSteps() {
        return ask("can");
    }

    /**
     * Says why nothing goes on, or that something does: after a run that ended with {@link Ended.Reason#RESTS}, whether the
     * program is over, deadlocked, waits for time, or waits for something that nothing brings. Threads that a run held count
     * as able to go.
     */
    public Rest rest() {
        List<String> words = ask("rest");
        List<EmulatedThread> threads =
                Stream.of(words.get(1).split(" ")).filter(t -> !t.isEmpty()).map(t -> new EmulatedThread(this, t)).toList();
        String shown = ask("rest shown").get(0).stripTrailing();
        return new Rest(Rest.Kind.valueOf(words.get(0).toUpperCase(Locale.ROOT)), threads, List.copyOf(words.subList(2, words.size())), shown);
    }

    /** Each live thread of the world's JVMs with its state and what it waits for. */
    public List<Waits> waits() {
        List<String> words = ask("waits");
        List<Waits> all = new ArrayList<>();
        for (int i = 0; i + 3 < words.size(); i += 4) {
            Optional<String> on = Optional.of(words.get(i + 2)).filter(o -> !o.isEmpty());
            Optional<EmulatedThread> owner =
                    Optional.of(words.get(i + 3)).filter(o -> !o.isEmpty()).map(o -> new EmulatedThread(this, o));
            all.add(new Waits(new EmulatedThread(this, words.get(i)), Thread.State.valueOf(words.get(i + 1)), on, owner));
        }
        return all;
    }

    public void step(String step) {
        if (!truth("step", step)) {
            throw new IllegalStateException("cannot happen now: " + describe(step));
        }
    }

    /**
     * Nothing sent between the two machines arrives. For one direction only, use {@code step("cut 0/1")}, from machine
     * 0 to machine 1.
     */
    public void cut(Machine a, Machine b) {
        // One of the two may be so already.
        ask("step", "cut " + a.number() + "/" + b.number());
        ask("step", "cut " + b.number() + "/" + a.number());
    }

    public void mend(Machine a, Machine b) {
        // One of the two may be so already.
        ask("step", "mend " + a.number() + "/" + b.number());
        ask("step", "mend " + b.number() + "/" + a.number());
    }

    public String describe(String step) {
        return ask("describe", step).get(0);
    }

    /**
     * Returns the world's own state at a path, as JSON: every field of every part, by its name in determino's code. The
     * path's parts are keys and indexes separated by {@code /}, as in {@code machines/0/processes/0/threads}; the empty path
     * is the world itself. What lies deeper than {@code depth} levels is {@code {"...": "12 entries"}}, and of more than 100
     * elements the first come. A path that leads nowhere throws IllegalArgumentException, which names the keys there.
     */
    public String state(String path, int depth) {
        return ask("state", path, depth).get(0);
    }

    /**
     * Sets what a host name resolves to on every machine from now on: addresses such as {@code "10.0.0.9"} or
     * {@code "fd00::9"}, in the order a lookup returns them. No addresses make the name unknown. Without this, a machine's
     * name resolves to its addresses. A machine always finds itself under its own name, and Java caches lookups for 30 seconds of machine time.
     */
    public void setAddresses(String name, String... addresses) {
        Object[] all = new Object[addresses.length + 1];
        all[0] = name;
        System.arraycopy(addresses, 0, all, 1, addresses.length);
        ask("addresses", all);
    }

    /** Sets whether a packet can be lost. */
    public void lossy(boolean lossy) {
        ask("lossy", lossy);
    }

    /** An independent copy of this world in its current state. */
    public World copy() {
        return new World(ask("copy"));
    }

    /**
     * Saves the entire world to a file, to be loaded by {@link #load} with the same version of determino and the same
     * JDK.
     */
    public void save(Path file) {
        ask("save", file.toAbsolutePath());
    }

    public static World load(Path file) {
        return new World(Native.answer(0, "load", file.toAbsolutePath().toString()));
    }

    /** Whether the entire state of the two worlds is the same. */
    public boolean sameAs(World other) {
        try {
            return truth("same", other.number);
        } finally {
            java.lang.ref.Reference.reachabilityFence(other);
        }
    }

    public static List<String> components() {
        return Native.answer(0, "components");
    }

    public Run run() {
        return new Run();
    }

    /**
     * A run in a simple schedule: the first thread that can run does so for a turn, then the next. If no thread can
     * run, the machines' own steps happen (pending stores, the disk, packets), and then time advances.
     */
    public final class Run {
        private record Stop(String threads, Point point) {}

        private final List<Stop> stops = new ArrayList<>();
        private String hold = "";
        private String only = "";
        private long turn = 10_000;
        private long maxSteps = 100_000_000;
        /** In nanoseconds. */
        private long time = Long.MAX_VALUE;
        private boolean arrives = true;
        private boolean disk = true;
        private String chaos = "";

        private Run() {}

        /** Runs until a thread reaches one of these points. */
        public Run until(Point... points) {
            Stream.of(points).forEach(p -> stops.add(new Stop("", p)));
            return this;
        }

        /** Runs until this thread reaches one of these points. */
        public Run until(EmulatedThread thread, Point... points) {
            Stream.of(points).forEach(p -> stops.add(new Stop(thread.id(), p)));
            return this;
        }

        /** Holds these threads so they do not advance, along with their stores that are not in memory yet. */
        public Run hold(EmulatedThread... threads) {
            hold = (hold + " " + numbers(threads)).strip();
            return this;
        }

        /** All threads except these do not run. */
        public Run only(EmulatedThread... threads) {
            only = (only + " " + numbers(threads)).strip();
            return this;
        }

        /** The maximum number of steps a thread takes before another thread gets a turn. */
        public Run turn(long steps) {
            turn = steps;
            return this;
        }

        /**
         * Makes the run legal but unusual, as this seed has it: threads take turns in a random order for random lengths,
         * stores and network data arrive late and in pieces, reads and writes transfer only a part, and waits end early or
         * late. A correct program still completes. The same seed on the same world gives the same run.
         */
        public Run chaos(long seed) {
            chaos = Long.toUnsignedString(seed);
            return this;
        }

        /**
         * The maximum number of steps in total, defaulting to about half a minute if not specified: a thread can spin
         * for what never comes.
         */
        public Run maxSteps(long steps) {
            maxSteps = steps;
            return this;
        }

        /** Prevents time from advancing, even if nothing else can happen. */
        public Run holdTime() {
            time = 0;
            return this;
        }

        /**
         * The maximum amount of time that advances when nothing else can happen; if threads only wait beyond that time,
         * the run stops. For a program with a thread that checks every minute and does nothing else.
         */
        public Run maxTime(java.time.Duration time) {
            this.time = time.toNanos();
            return this;
        }

        /**
         * Data sent over a socket stays in transit until the {@code arrive} step delivers it. Otherwise, it arrives
         * immediately.
         */
        public Run holdNetwork() {
            arrives = false;
            return this;
        }

        /**
         * Disks do not automatically flush pending changes, so anything programs do not sync stays unsafe. Without
         * this, they flush pending changes when nothing else can happen.
         */
        public Run holdDisk() {
            disk = false;
            return this;
        }

        public Ended go() {
            List<Object> words = new ArrayList<>(List.of(hold, only, turn, maxSteps, time, arrives, disk, chaos));
            for (Stop s : stops) {
                words.addAll(List.of(s.threads, s.point.words().size()));
                words.addAll(s.point.words());
            }
            List<String> ended = ask("run", words.toArray());
            Ended.Reason reason = Ended.Reason.valueOf(ended.get(0).toUpperCase(Locale.ROOT));
            long steps = Long.parseLong(ended.get(1));
            if (reason != Ended.Reason.AT) {
                return new Ended(reason, Optional.empty(), Optional.empty(), steps);
            }
            Point point = stops.get(Integer.parseInt(ended.get(3))).point;
            return new Ended(reason, Optional.of(new EmulatedThread(World.this, ended.get(2))), Optional.of(point), steps);
        }

        private static String numbers(EmulatedThread... threads) {
            return Stream.of(threads).map(EmulatedThread::id).collect(Collectors.joining(" "));
        }
    }

    /**
     * Releases the resources used by the world. Without calling this, they are released some time after the world is no
     * longer referenced.
     */
    @Override
    public void close() {
        cleanable.clean();
    }
}
