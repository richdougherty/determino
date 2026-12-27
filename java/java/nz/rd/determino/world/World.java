package nz.rd.determino.world;

import java.lang.ref.Cleaner;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Some machines and the network between them. It is plain data, and nothing in it happens by itself: {@link #can} names each
 * thing that can happen next, {@link #step} lets one happen, and {@link #run} many in a plain order. Threads can share one:
 * each call has it for itself.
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
     * A machine for a program that stands beside the test: a class with a {@code main}, also one within the test's class. It has the
     * test's own class path.
     */
    public Machine.Settings java(Class<?> main) {
        return java(System.getProperty("java.class.path"), main.getName());
    }

    /**
     * A machine for a Java program. {@code files} is a directory of class files or a jar, or a class path of several, as the
     * {@code java} command has it.
     */
    public Machine.Settings java(String files, String main) {
        return new Machine.Settings(this, files, main);
    }

    /** A machine with Linux on which nothing runs yet, for processes that the test plays: {@link Machine#process}. */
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

    /** Of all machines, those that aren't gone. */
    public List<EmulatedThread> threads() {
        return ask("threads").stream().map(t -> new EmulatedThread(this, t)).toList();
    }

    /** Each thing that can happen next, as {@link #step} takes it. */
    public List<String> can() {
        return ask("can");
    }

    public void step(String step) {
        if (!truth("step", step)) {
            throw new IllegalStateException("it can't happen now: " + describe(step));
        }
    }

    /** Nothing that either sends to the other arrives. For one way only: {@code step("cut 0/1")}, from machine 0 to 1. */
    public void cut(Machine a, Machine b) {
        step("cut " + a.number() + "/" + b.number());
        step("cut " + b.number() + "/" + a.number());
    }

    public void mend(Machine a, Machine b) {
        step("mend " + a.number() + "/" + b.number());
        step("mend " + b.number() + "/" + a.number());
    }

    public String describe(String step) {
        return ask("describe", step).get(0);
    }

    /** Whether a packet can be lost. */
    public void lossy(boolean lossy) {
        ask("lossy", lossy);
    }

    /** Another that is the same now, and goes its own way. */
    public World copy() {
        return new World(ask("copy"));
    }

    /** All of it into a file, for {@link #load} by the same version of determino, where the same JDK is. */
    public void save(Path file) {
        ask("save", file.toAbsolutePath());
    }

    public static World load(Path file) {
        return new World(Native.answer(0, "load", file.toAbsolutePath().toString()));
    }

    /** Whether all of the two is the same. */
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
     * A run in a plain order: the first thread that can go does so for a turn, then the next. If none can, the machines' own
     * steps come: stores that wait, the disk, packets; and then time goes by.
     */
    public final class Run {
        private record Stop(String threads, Point point) {}

        private final List<Stop> stops = new ArrayList<>();
        private String hold = "";
        private String only = "";
        private long turn = 10_000;
        private long most = 100_000_000;
        /** In nanoseconds. */
        private long time = Long.MAX_VALUE;
        private boolean arrives = true;
        private boolean disk = true;

        private Run() {}

        /** Until a thread stands at one of these. */
        public Run until(Point... points) {
            Stream.of(points).forEach(p -> stops.add(new Stop("", p)));
            return this;
        }

        /** Until this thread does. */
        public Run until(EmulatedThread thread, Point... points) {
            Stream.of(points).forEach(p -> stops.add(new Stop(thread.number(), p)));
            return this;
        }

        /** These stand still, with the stores of theirs that aren't in memory yet. */
        public Run hold(EmulatedThread... threads) {
            hold = (hold + " " + numbers(threads)).strip();
            return this;
        }

        /** All but these stand still. */
        public Run only(EmulatedThread... threads) {
            only = (only + " " + numbers(threads)).strip();
            return this;
        }

        /** So many steps a thread does at most before it is another's turn. */
        public Run turn(long steps) {
            turn = steps;
            return this;
        }

        /** So many steps at most, some half a minute if it isn't said: a thread can spin for what never comes. */
        public Run most(long steps) {
            most = steps;
            return this;
        }

        /** No time goes by, also if nothing else can happen. */
        public Run holdTime() {
            time = 0;
            return this;
        }

        /**
         * So much time goes by at most where nothing else can happen: where threads only wait for later than that, the run
         * rests. For a program with a thread that looks round every minute and does nothing else.
         */
        public Run most(java.time.Duration time) {
            this.time = time.toNanos();
            return this;
        }

        /** What a socket sends stays on its way until the step {@code arrive} lets it come. Else it is there at once. */
        public Run holdNetwork() {
            arrives = false;
            return this;
        }

        /** The disks don't do by themselves what waits, so what programs don't sync stays unsafe. Else they do it when nothing else can happen. */
        public Run holdDisk() {
            disk = false;
            return this;
        }

        public Ended go() {
            List<Object> words = new ArrayList<>(List.of(hold, only, turn, most, time, arrives, disk));
            for (Stop s : stops) {
                words.addAll(List.of(s.threads, s.point.words().size()));
                words.addAll(s.point.words());
            }
            List<String> ended = ask("run", words.toArray());
            Ended.Why why = Ended.Why.valueOf(ended.get(0).toUpperCase(java.util.Locale.ROOT));
            long steps = Long.parseLong(ended.get(1));
            if (why != Ended.Why.AT) {
                return new Ended(why, Optional.empty(), Optional.empty(), steps);
            }
            Point point = stops.get(Integer.parseInt(ended.get(3))).point;
            return new Ended(why, Optional.of(new EmulatedThread(World.this, ended.get(2))), Optional.of(point), steps);
        }

        private static String numbers(EmulatedThread... threads) {
            return Stream.of(threads).map(EmulatedThread::number).collect(Collectors.joining(" "));
        }
    }

    /** Gives back what it takes up. Without it, that happens some time after nobody has the world any more. */
    @Override
    public void close() {
        cleanable.clean();
    }
}
