package nz.rd.determino.world;

import java.lang.ref.Cleaner;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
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
    /** Of each process, by its id. */
    private final Map<String, List<NativeLibrary>> libraries = new LinkedHashMap<>();
    /** The functions of native libraries that wait for Java: for each thread those it is in, the innermost first. */
    private final Map<String, Deque<JavaCall>> waiting = new HashMap<>();
    /** The servers that the test plays, by the ids of their processes. */
    final Map<String, Server> servers = new LinkedHashMap<>();
    /** What {@link #attach} was given, by the ids of the processes. */
    private final Map<String, Runnable> attached = new LinkedHashMap<>();
    private final Map<String, Consumer<? super World>> follows = new LinkedHashMap<>();
    /** While a {@link FaultSweep} is made: the system calls of the runs. */
    FaultSweeps.Watch watch;
    /** Of a copy: for each thread how many of those the original had. */
    private final Map<String, Integer> left = new HashMap<>();

    public World() {
        this(Native.answer(0, "new"));
    }

    World(List<String> made) {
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
     * Says why nothing goes on, or that something does: after a run that ended with {@link Ended.Reason#IDLE}, whether the
     * program is over, deadlocked, waits for time, or waits for something that nothing brings. Threads that a run held count
     * as able to go.
     */
    public Rest stopReason() {
        List<String> words = ask("rest");
        List<EmulatedThread> threads =
                Stream.of(words.get(1).split(" ")).filter(t -> !t.isEmpty()).map(t -> new EmulatedThread(this, t)).toList();
        String shown = ask("rest shown").get(0).stripTrailing();
        return new Rest(Rest.Kind.valueOf(words.get(0).toUpperCase(Locale.ROOT)), threads, List.copyOf(words.subList(2, words.size())), shown);
    }

    /**
     * Each live thread of the world's JVMs with its state and what it waits for. A thread that has returned from
     * {@code main} and waits for the others to end ({@link EmulatedThread#endsJvm}) is RUNNABLE, as a thread dump of a JVM
     * has it.
     */
    public List<Waits> threadStates() {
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

    /**
     * One line for each live thread: its name, whether it can go or what it waits for, and its innermost two calls outside
     * the JDK. Print it after a run to see where everything stands.
     */
    public String where() {
        Map<EmulatedThread, Waits> waits = new LinkedHashMap<>();
        threadStates().forEach(w -> waits.put(w.thread(), w));
        List<String> lines = new ArrayList<>();
        for (EmulatedThread t : threads()) {
            Waits w = waits.get(t);
            boolean canGo = t.canGo();
            String state = canGo ? "can go" : w == null ? "waits" : w.state().name().toLowerCase(Locale.ROOT).replace('_', ' ');
            if (w != null && w.on().isPresent()) {
                state += " for " + w.on().get() + w.owner().map(o -> ", held by " + o.name().orElse(o.id())).orElse("");
            }
            List<Call> own = t.calls().stream().filter(c -> !c.className().isEmpty()).toList();
            List<Call> calls = own.stream().filter(c -> !isOfTheJdk(c.className())).limit(2).toList();
            String at = (calls.isEmpty() ? own.stream().limit(1).toList() : calls).stream()
                    .map(c -> c.className() + "." + c.method() + (c.line().isPresent() ? ":" + c.line().getAsInt() : ""))
                    .collect(Collectors.joining(" < "));
            String name = t.name().orElse(t.id());
            EmulatedProcess process = t.process();
            if (process instanceof ScriptedProcess) {
                // A process that a test plays has no program to be anywhere in.
                name = process.command().stream().findFirst().orElse(name);
                state = "scripted" + (canGo ? "" : ", waits");
            }
            lines.add(name + ": " + state + (at.isEmpty() ? "" : "; in " + at));
        }
        return String.join("\n", lines);
    }

    private static boolean isOfTheJdk(String className) {
        return className.startsWith("java.") || className.startsWith("jdk.") || className.startsWith("sun.");
    }

    /**
     * Lets this much time go by on all machines, and runs the program meanwhile: see {@link Run#advanceTime}, which can also hold
     * threads.
     */
    public Ended advanceTime(Duration time) {
        return run().advanceTime(time);
    }

    /**
     * Returns what threads read from TCP connections and wrote to them while the world was observed ({@link #observe}),
     * in the order of the steps. Each entry is one read or write of one thread.
     */
    public List<Traffic> traffic() {
        List<String> words = ask("traffic");
        List<Traffic> all = new ArrayList<>();
        for (int i = 0; i + 6 < words.size(); i += 7) {
            all.add(new Traffic(
                    new EmulatedThread(this, words.get(i)),
                    Long.parseLong(words.get(i + 1)),
                    words.get(i + 2),
                    Boolean.parseBoolean(words.get(i + 3)),
                    words.get(i + 4),
                    words.get(i + 5),
                    words.get(i + 6).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
        }
        return all;
    }

    /**
     * Returns every load and store of a field since the history began, in order: which thread, at which line, what it loaded
     * or stored, and whether a load gave an older value than the last store's. The world needs a history
     * ({@link #recordHistory} before the first run), which is replayed with the log on; the world stays as it is. Loads and stores that an intrinsic does in one step with
     * others, such as those of {@code System.arraycopy}, are not listed.
     *
     * @param places fields such as {@code "Till.balance"} of any object of the class, or {@code "store Till.balance"} for
     *     one kind of access; {@code "int[]"} for the elements of arrays
     */
    public List<LoggedAccess> accessLog(String... places) {
        List<String> words = ask("access log", (Object[]) places);
        List<LoggedAccess> all = new ArrayList<>();
        for (int i = 0; i + 8 < words.size(); i += 9) {
            all.add(new LoggedAccess(words.get(i), access(words.subList(i + 1, i + 6)), LoggedAccess.value(words.get(i + 6)),
                    LoggedAccess.value(words.get(i + 7)), Boolean.parseBoolean(words.get(i + 8))));
        }
        return all;
    }

    /**
     * Returns the loads since the history began that returned an older value than another thread had already stored, in order. Such a
     * load is possible with every memory model but {@code plain}: the store is still in a store buffer, or an ARM, RISC-V or POWER
     * processor loaded early. {@link #accessLog} then lists all accesses to such a field. A stale load is not an error in itself.
     * What the JDK's concurrent classes load for themselves is not listed, but the values of {@code AtomicInteger} and similar classes
     * are. The world needs a history ({@link #recordHistory} before the first run), which is replayed; the world stays as it is.
     */
    public List<StaleLoad> staleLoads() {
        List<String> words = ask("stale loads");
        List<StaleLoad> all = new ArrayList<>();
        for (int i = 0; i + 13 < words.size(); i += 14) {
            all.add(new StaleLoad(words.get(i), access(words.subList(i + 1, i + 6)), words.get(i + 6),
                    access(words.subList(i + 7, i + 12)), words.get(i + 12), Long.parseLong(words.get(i + 13))));
        }
        return all;
    }

    /**
     * Returns the calls of a method that should be followed by a call of another and are not, such as a connection that is borrowed from
     * a pool and never given back, and the calls of the other that come once too often. The calls belong together by the object that
     * {@code acquire} returned: {@code release} is called on it or has it as an argument. If {@code acquire} returns no object, it is
     * the one that {@code acquire} was called on. A call that returns null or false, or throws an exception, acquires nothing. The world
     * needs a history ({@link #recordHistory} before the first run), which is replayed; the world stays as it is.
     *
     * @param acquire the method that acquires something, such as {@code shop.Pool.borrow}
     * @param release the method that releases it, such as {@code shop.Pool.giveBack}
     */
    public List<UnpairedCall> unpairedCalls(String acquire, String release) {
        List<String> words = ask("unpaired calls", acquire, release);
        List<UnpairedCall> all = new ArrayList<>();
        for (int i = 0; i < words.size(); i += 12) {
            List<String> earlier = words.subList(i + 7, i + 12);
            all.add(new UnpairedCall(words.get(i), access(words.subList(i + 2, i + 7)), Boolean.parseBoolean(words.get(i + 1)),
                    earlier.get(0).isEmpty() ? Optional.empty() : Optional.of(access(earlier))));
        }
        return all;
    }

    /**
     * Returns the output of threads that had changed a file before, when a power failure would still have undone that change. If the output
     * says that something is saved, such as a reply to a client, it says so too early. Whether it says anything about the file is for the
     * reader to judge. Output is what the program sends over a socket or writes to the console; only what one thread does itself is
     * compared. The machine needs a file system with rules for power failures; without them every write is durable at once. The world
     * needs a history ({@link #recordHistory} before the first run), which is replayed; the world stays as it is.
     */
    public List<UnsyncedOutput> unsyncedOutputs() {
        List<String> words = ask("unsynced outputs");
        List<UnsyncedOutput> all = new ArrayList<>();
        for (int i = 0; i < words.size(); i += 14) {
            all.add(new UnsyncedOutput(words.get(i), words.get(i + 1), access(words.subList(i + 2, i + 7)), words.get(i + 7),
                    access(words.subList(i + 8, i + 13)), Long.parseLong(words.get(i + 13))));
        }
        return all;
    }

    /**
     * Returns the threads that wait for a notification that was already sent: the last {@code notify}, {@code notifyAll} or {@code signal}
     * of the monitor came when no thread was waiting, and nothing records it for a thread that waits later. Covered are
     * {@code Object.wait} and {@code Condition.await} without a time limit; an {@code unpark} is not lost. Threads that wait inside a
     * class of the JDK, such as a worker at an empty queue, are left out ({@link #allMissedNotifications}). The world needs a history
     * ({@link #recordHistory} before the first run), which is replayed; the world stays as it is.
     */
    public List<MissedNotification> missedNotifications() {
        return missed(false);
    }

    /** As {@link #missedNotifications}, and also the threads that wait inside a class of the JDK. */
    public List<MissedNotification> allMissedNotifications() {
        return missed(true);
    }

    private List<MissedNotification> missed(boolean all) {
        List<String> words = ask("missed notifications", Boolean.toString(all));
        List<MissedNotification> found = new ArrayList<>();
        for (int i = 0; i < words.size(); i += 8) {
            found.add(new MissedNotification(new EmulatedThread(this, words.get(i)), words.get(i + 1), words.get(i + 2),
                    access(words.subList(i + 3, i + 8))));
        }
        return found;
    }

    /**
     * Returns the lock order inversions of the run: threads that acquire the same locks in different orders, which can end in a deadlock,
     * also of a run that did not. Covered are monitors, {@code ReentrantLock} and the write lock of {@code ReentrantReadWriteLock}. A
     * lock acquired with {@code tryLock} is never the second one, as no thread waits for it. Threads that cannot run at the same time,
     * because one starts after the other was joined, are left out, and so are inversions under a common lock
     * ({@link #guardedLockOrderInversions}). Other means that keep threads apart, such as a queue, are not considered: each is a potential
     * deadlock, not a certain one. The world needs a history ({@link #recordHistory} before the first run), which is replayed; the
     * world stays as it is.
     */
    public List<LockOrderInversion> lockOrderInversions() {
        return inversions().stream().filter(i -> i.guard().isEmpty()).toList();
    }

    /** As {@link #lockOrderInversions}, but the inversions that cannot deadlock because the threads hold a common lock around both. */
    public List<LockOrderInversion> guardedLockOrderInversions() {
        return inversions().stream().filter(i -> i.guard().isPresent()).toList();
    }

    private List<LockOrderInversion> inversions() {
        var words = ask("lock order inversions").iterator();
        List<LockOrderInversion> all = new ArrayList<>();
        while (words.hasNext()) {
            int threads = Integer.parseInt(words.next());
            String guard = words.next();
            long times = Long.parseLong(words.next());
            List<LockOrderInversion.Nested> nested = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                nested.add(new LockOrderInversion.Nested(acquisition(words), acquisition(words)));
            }
            all.add(new LockOrderInversion(List.copyOf(nested), guard.isEmpty() ? Optional.empty() : Optional.of(guard), times));
        }
        return all;
    }

    private LockOrderInversion.Acquisition acquisition(java.util.Iterator<String> words) {
        String lock = words.next();
        Race.Access access = access(List.of(words.next(), words.next(), words.next(), words.next(), words.next()));
        return new LockOrderInversion.Acquisition(lock, access, words.next().lines().toList());
    }

    /**
     * Returns the files, sockets, selectors and pipes that the program can no longer close: they are open, and nothing that a thread or a
     * static field can reach has the object. After a process has ended, these are what was open at its end. A {@code Cleaner} of the JDK
     * may close such a file at a later garbage collection. The world needs a history ({@link #recordHistory} before the first run), which
     * is replayed; the world stays as it is.
     */
    public List<LeakedFile> leakedFiles() {
        return openFiles().stream().filter(f -> !f.isReachable() && !f.isJdk()).toList();
    }

    /**
     * Returns everything that programs have open, or had open when they ended, with who opened it: as {@link #leakedFiles}, but also what
     * the program could still close, and what the JDK opened for itself, such as the jars of the class path.
     */
    public List<LeakedFile> openFiles() {
        List<String> words = ask("leaked files");
        List<LeakedFile> all = new ArrayList<>();
        for (int i = 0; i + 12 < words.size(); i += 13) {
            all.add(new LeakedFile(words.get(i + 2), words.get(i + 3), access(words.subList(i + 4, i + 9)),
                    words.get(i + 12).lines().toList(), words.get(i), Integer.parseInt(words.get(i + 1)),
                    Boolean.parseBoolean(words.get(i + 9)), Boolean.parseBoolean(words.get(i + 10)), Boolean.parseBoolean(words.get(i + 11))));
        }
        return all;
    }

    /**
     * Starts a replay of the history up to now that records what the options ask for, in parts: see {@link Analysis}. What happens to this
     * world in the meantime does not change the result. The world needs a history ({@link #recordHistory} before the first run).
     */
    public Analysis analyze(AnalysisOptions options) {
        return new Analysis(new World(ask("analyze", options.words())));
    }

    /**
     * Returns what became of all data that was sent while the world was observed ({@link #observe}): for each connection the bytes
     * written, read, buffered, in flight, and dropped, and the datagrams that failed, were resent, or were not delivered. Observe the
     * world from the start. Connections with the same addresses and ports count as one.
     */
    public NetworkSummary networkSummary() {
        return NetworkSummary.of(ask("network summary"));
    }

    /**
     * Profiles the steps of the threads in these runs of this world, however they are run, except by {@link #step} and
     * {@link EmulatedThread#step}:
     *
     * <pre>{@code
     * System.out.println(world.profile(() -> world.run().go()));
     * }</pre>
     *
     * <p>One of 1009 steps is sampled. The runs are the same as without a profile, and the same runs have the same profile.
     */
    public Profile profile(Runnable runs) {
        ask("profile", 1009);
        List<String> words;
        try {
            runs.run();
        } finally {
            words = ask("profiled");
        }
        return profileOf(words);
    }

    /**
     * The profile of everything that happened since the history began ({@link #recordHistory}), including single steps. The history
     * is replayed, which takes as long as the run did, and the world stays as it is.
     */
    public Profile historyProfile() {
        requireHistory();
        return profileOf(ask("history profile", 1009));
    }

    private static Profile profileOf(List<String> words) {
        List<Profile.Steps> all = new ArrayList<>();
        for (int i = 0; i + 3 < words.size();) {
            int calls = i + 4, end = calls + Integer.parseInt(words.get(i + 3));
            all.add(new Profile.Steps(words.get(i), words.get(i + 1), List.copyOf(words.subList(calls, end)), Long.parseLong(words.get(i + 2))));
            i = end;
        }
        return new Profile(List.copyOf(all));
    }

    /**
     * Returns what a debugger shows of the whole history as JSON, which is the same in each language: {@code findings},
     * {@code timeline}, {@code profile} or {@code snapshot}. {@code docs/reference/reports.md} has the fields. Except for a snapshot,
     * the history is replayed once, and the world stays as it is. Findings can also come from {@link Analysis#world}.
     */
    public String report(String name) {
        return report(name, "{}");
    }

    /** The same with options, as JSON: {@code {"kinds": ["data-race"]}}. */
    public String report(String name, String options) {
        return ask("report", name, options).get(0);
    }

    /**
     * Returns when each thread ran since the history began, and what state it was in otherwise. Printed, it is a chart with one line
     * for each thread. The world needs a history ({@link #recordHistory} before the first run), which is replayed; the world stays as
     * it is. In a long history, the time at which another thread changed a state is rounded, by at most 1/5000 of its steps.
     */
    public Timeline timeline() {
        return timeline(100);
    }

    /** The same, with a chart of this width in characters. */
    public Timeline timeline(int width) {
        requireHistory();
        List<String> words = ask("timeline", Math.max(width, 1));
        Map<String, Timeline.ThreadTimeline> threads = new LinkedHashMap<>();
        for (int i = 1; i + 4 < words.size(); i += 5) {
            Optional<String> name = Optional.of(words.get(i + 1)).filter(n -> !n.isEmpty());
            threads.computeIfAbsent(words.get(i), who ->
                    new Timeline.ThreadTimeline(new EmulatedThread(this, who), name, new ArrayList<>())).spans().add(
                    new Timeline.Span(Long.parseLong(words.get(i + 2)), Long.parseLong(words.get(i + 3)), words.get(i + 4)));
        }
        return new Timeline(List.copyOf(threads.values()), words.get(0));
    }

    /**
     * Returns the races and the updates that can be lost ({@link #races}, {@link #lostUpdates}) as text: one line for each field and
     * pair of places, with how often, the most frequent last; objects of one class count as one field. Threads that ended with an
     * exception are named at the end, as a program that stopped early has few races to show. For a first look at a large program.
     */
    public String racesReport() {
        Function<Race.Access, String> place = a -> " at " + a.location().split(" from ")[0];
        Map<String, Long> counted = new LinkedHashMap<>();
        for (Race race : races()) {
            Race.Access first = race.first(), second = race.second();
            counted.merge(fieldOf(race.name()) + ": " + first.op().name().toLowerCase(Locale.ROOT) + place.apply(first) + " | "
                    + second.op().name().toLowerCase(Locale.ROOT) + place.apply(second), race.times(), Long::sum);
        }
        Set<String> updates = new LinkedHashSet<>();
        for (LostUpdate u : lostUpdates()) {
            updates.add(fieldOf(u.name()) + ": load" + place.apply(u.load()) + ", store" + place.apply(u.store())
                    + ", another's store" + place.apply(u.other()));
        }
        List<String> lines = new ArrayList<>();
        counted.entrySet().stream().sorted(Map.Entry.comparingByValue())
                .forEach(e -> lines.add(String.format("%6d  %s", e.getValue(), e.getKey())));
        lines.add(counted.size() + (counted.size() == 1 ? " kind" : " kinds") + " of data race");
        updates.forEach(u -> lines.add("        " + u));
        lines.add(updates.size() + (updates.size() == 1 ? " update" : " updates") + " that can be lost");
        machines().stream().flatMap(m -> m.console().lines()).filter(l -> l.startsWith("Exception in thread "))
                .forEach(l -> lines.add("uncaught exception, so the report may be incomplete: " + l));
        return String.join("\n", lines);
    }

    /** {@code Till@179784.balance} and {@code Till@179800.balance} are both {@code Till.balance}. */
    private static String fieldOf(String name) {
        return name.replaceFirst("@[^.]*(?=\\.)", "");
    }

    /**
     * Returns the sockets of all machines with their buffers and the threads blocked in them. A connection has two, one
     * for each end.
     */
    public List<SocketState> sockets() {
        List<String> words = ask("sockets");
        List<SocketState> all = new ArrayList<>();
        for (int i = 0; i < words.size(); i += 12) {
            all.add(new SocketState(
                    Integer.parseInt(words.get(i)),
                    Integer.parseInt(words.get(i + 1)),
                    words.get(i + 2),
                    Boolean.parseBoolean(words.get(i + 3)),
                    words.get(i + 4),
                    words.get(i + 5),
                    Long.parseLong(words.get(i + 6)),
                    Long.parseLong(words.get(i + 7)),
                    Integer.parseInt(words.get(i + 8)),
                    Integer.parseInt(words.get(i + 9)),
                    threadsOf(words.get(i + 10)),
                    threadsOf(words.get(i + 11))));
        }
        return List.copyOf(all);
    }

    private List<EmulatedThread> threadsOf(String ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return java.util.Arrays.stream(ids.split(",")).map(id -> new EmulatedThread(this, id)).toList();
    }

    /**
     * Returns everything that waits for a clock, the next first: waits, sleeps and delayed calls of threads, data on its way over a
     * link with latency or limited bandwidth, and the system's own timeouts. What is due already isn't included:
     * {@link #possibleSteps} has that. Each machine has its own clocks, so one that is moved alone changes only what waits for it.
     */
    public List<PendingEvent> pendingEvents() {
        List<String> words = ask("pending");
        List<PendingEvent> all = new ArrayList<>();
        for (int i = 0; i < words.size(); i += 5) {
            String thread = words.get(i + 3);
            all.add(new PendingEvent(
                    new Machine(this, Integer.parseInt(words.get(i))),
                    Duration.ofNanos(Long.parseLong(words.get(i + 1))),
                    PendingEvent.Kind.valueOf(words.get(i + 2).toUpperCase(Locale.ROOT).replace('-', '_')),
                    thread.isEmpty() ? Optional.empty() : Optional.of(new EmulatedThread(this, thread)),
                    words.get(i + 4)));
        }
        return List.copyOf(all);
    }

    /**
     * Moves the clocks of all machines forward by the same time, to when the first of {@link #pendingEvents} is due, and returns
     * that event; empty if nothing is pending. No thread runs, and nothing happens by itself: the event can happen from now on, by
     * {@link #run} or {@link #step}. Run what can go already before this, as {@code run().holdTime().go()} does, or its next wait
     * isn't known yet.
     */
    public Optional<PendingEvent> advanceToNextEvent() {
        List<PendingEvent> pending = pendingEvents();
        ask("ticks to next").forEach(this::step);
        return pending.stream().findFirst();
    }

    /** Returns what was sent and has not arrived: of each connection what one end has sent, and each datagram. */
    public List<InFlight> inFlight() {
        List<String> words = ask("in flight");
        List<InFlight> all = new ArrayList<>();
        for (int i = 0; i < words.size(); i += 6) {
            String flags = words.get(i + 3);
            all.add(new InFlight(
                    words.get(i),
                    words.get(i + 1),
                    words.get(i + 2),
                    flags.isEmpty() ? java.util.Set.of() : java.util.Set.of(flags.split(",")),
                    words.get(i + 4).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1),
                    words.get(i + 5)));
        }
        return List.copyOf(all);
    }

    /** Returns {@link #traffic()} of the connections with this port at either end. */
    public List<Traffic> traffic(int port) {
        return traffic().stream().filter(t -> t.hasPort(port)).toList();
    }

    /**
     * Looks for data races from now on; {@link #races} returns them. What it keeps lies beside the world: such a world takes
     * the same steps as another, several times more slowly.
     */
    public void detectRaces(boolean on) {
        ask("detect races", String.valueOf(on));
    }

    /**
     * The same for these packages or classes only, such as {@code "org.example.cache"}: accesses by their methods and accesses to
     * their objects are noted, so races between two other places are not found. All locks and volatile accesses still order the
     * threads. It takes much less memory in a large program.
     */
    public void detectRaces(String... packages) {
        ask("detect races in", (Object[]) packages);
    }

    /** The same with options, such as {@code new RaceOptions().packages("org.example").exclusiveCalls("org.example.Ring.poll")}. */
    public void detectRaces(RaceOptions options) {
        ask("detect races with", options.words());
    }

    /**
     * Returns the data races of the runs since {@link #detectRaces}: pairs of accesses to one field or array element, from two
     * threads, at least one of them a store and at least one of them plain, that the Java memory model leaves unordered. Only
     * accesses that the runs made are compared, in whichever order they came. Each pair of places in the code is listed once.
     * Races that lie within {@code java.lang}, {@code java.util.concurrent} and the JDK's internal classes on both sides are left
     * out.
     */
    public List<Race> races() {
        return racesOf(ask("races"));
    }

    /**
     * Returns the pairs of accesses that are no data race in this run only because one thread took a lock after the other had
     * released it, though the lock guards at most one of the two accesses. In another order of the threads they can race. Needs
     * {@link RaceOptions#includePotential}, or a history ({@code recordHistory(true)}).
     */
    public List<Race> potentialRaces() {
        return racesOf(ask("races through locks"));
    }

    private List<Race> racesOf(List<String> words) {
        List<Race> all = new ArrayList<>();
        for (int i = 0; i + 11 < words.size(); i += 12) {
            all.add(new Race(words.get(i), access(words.subList(i + 2, i + 7)), access(words.subList(i + 7, i + 12)),
                    Long.parseLong(words.get(i + 1))));
        }
        return all;
    }

    /**
     * Returns what orders two accesses of the runs so far: the locks, volatile accesses, compare-and-swaps and thread starts by which
     * the second thread came after the first access. It explains why {@link #races} does not list the two. Empty if nothing orders
     * them: then they can be a data race. Needs {@code recordHistory(true)} before the first run; the history is replayed.
     *
     * @param one an access of this world, from {@link #accessLog}, {@link #races} or {@link #lostUpdates}
     * @param other another one, in either order; it can be an access to another value
     */
    public Optional<HappensBefore> happensBefore(Race.Access one, Race.Access other) {
        if (one.op() == Race.Op.CALL || other.op() == Race.Op.CALL) {
            throw new IllegalArgumentException("happensBefore takes accesses, not calls: races() lists two calls only if nothing orders them");
        }
        Race.Access first = other.step() < one.step() ? other : one;
        Race.Access second = first == one ? other : one;
        List<String> words = ask("happens before", first.thread().id(), first.step(), second.thread().id(), second.step());
        if (words.isEmpty()) {
            return Optional.empty();
        }
        List<HappensBefore.Step> steps = new ArrayList<>();
        for (int i = 1; i + 4 < words.size(); i += 5) {
            steps.add(new HappensBefore.Step(new EmulatedThread(this, words.get(i)), words.get(i + 1), words.get(i + 2),
                    words.get(i + 3), Long.parseLong(words.get(i + 4))));
        }
        return Optional.of(new HappensBefore(first, second, List.copyOf(steps)));
    }

    /**
     * Returns the threads that nothing can wake: they wait, without a time limit, for an object that no other thread can reach, such
     * as a future that the program lost. Only an interrupt can still wake one, if the program kept its {@code Thread} object.
     */
    public List<EmulatedThread> leakedThreads() {
        return ask("leaked").stream().map(t -> new EmulatedThread(this, t)).toList();
    }

    /**
     * Returns the updates that can be lost, from the runs since {@link #detectRaces}: a thread loads a value and later stores
     * to it, and another thread can store in between, because no lock is held from the load to the store. {@code count++} on a
     * volatile field is one, and so is a balance read by one {@code synchronized} method and written by another. Considered are
     * values whose accesses are all volatile, or all under one monitor or {@code ReentrantLock}. A lost update is possible,
     * not certain: the stored value may have nothing to do with the loaded one.
     */
    public List<LostUpdate> lostUpdates() {
        List<String> words = ask("lost updates");
        List<LostUpdate> all = new ArrayList<>();
        for (int i = 0; i + 15 < words.size(); i += 16) {
            all.add(new LostUpdate(words.get(i), access(words.subList(i + 1, i + 6)), access(words.subList(i + 6, i + 11)),
                    access(words.subList(i + 11, i + 16))));
        }
        return all;
    }

    private Race.Access access(List<String> words) {
        return new Race.Access(new EmulatedThread(this, words.get(0)), words.get(1),
                Race.Op.valueOf(words.get(2).toUpperCase(Locale.ROOT)), words.get(3), Long.parseLong(words.get(4)));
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
    public void disconnect(Machine a, Machine b) {
        // One of the two may be so already.
        ask("step", "cut " + a.number() + "/" + b.number());
        ask("step", "cut " + b.number() + "/" + a.number());
    }

    public void reconnect(Machine a, Machine b) {
        // One of the two may be so already.
        ask("step", "mend " + a.number() + "/" + b.number());
        ask("step", "mend " + b.number() + "/" + a.number());
    }

    /**
     * Sets how long traffic between the two machines takes in each direction from now on; zero removes the latency. What
     * is already in transit keeps the latency it was sent with. For one direction only, use
     * {@code step("latency 0/1/50000000")}: 50 milliseconds from machine 0 to machine 1.
     */
    public void setLatency(Machine a, Machine b, Duration latency) {
        step("latency " + a.number() + "/" + b.number() + "/" + latency.toNanos());
        step("latency " + b.number() + "/" + a.number() + "/" + latency.toNanos());
    }

    /**
     * Limits how many bytes per second the link between the two machines carries in each direction from now on; zero removes
     * the limit. Data waits until the link has sent what was written before it, by any connection, and then takes the
     * link's latency. Headers do not count.
     */
    public void setBandwidth(Machine a, Machine b, long bytesPerSecond) {
        step("bandwidth " + a.number() + "/" + b.number() + "/" + bytesPerSecond);
        step("bandwidth " + b.number() + "/" + a.number() + "/" + bytesPerSecond);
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
     * Returns the monitors ({@code synchronized}) that a thread owns, is blocked entering, or waits on. For locks of
     * {@code java.util.concurrent}, see {@link #threadStates}.
     */
    public List<MonitorState> monitors() {
        List<String> words = ask("monitors");
        Function<String, List<EmulatedThread>> threads =
                ids -> ids.isEmpty() ? List.of() : Stream.of(ids.split(",")).map(t -> new EmulatedThread(this, t)).toList();
        List<MonitorState> all = new ArrayList<>();
        for (int i = 0; i + 6 < words.size(); i += 7) {
            all.add(new MonitorState(
                    new EmulatedProcess(this, words.get(i)),
                    words.get(i + 1),
                    threads.apply(words.get(i + 2)).stream().findFirst(),
                    Optional.of(words.get(i + 3)).filter(v -> !v.isEmpty()),
                    Integer.parseInt(words.get(i + 4)),
                    threads.apply(words.get(i + 5)),
                    threads.apply(words.get(i + 6))));
        }
        return all;
    }

    /**
     * Injects a datagram that no program sent, with any sender address (a spoofed datagram). It arrives by a network step, like any
     * other. Injecting the data and addresses of an earlier datagram resends it, at any later time.
     *
     * @param sender an IPv4 address and a port, such as {@code "10.0.0.2:5000"}; it need not exist
     * @param receiver the address and port of a machine or a group (multicast)
     */
    public void injectDatagram(byte[] data, String sender, String receiver) {
        ask("datagram", sender, receiver, new String(data, java.nio.charset.StandardCharsets.ISO_8859_1));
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

    /**
     * Returns every fault that can be brought about now. Each was tried on a copy of the world, so {@link #step} with its
     * {@link Fault#step} succeeds. Faults that need a place or an amount, such as {@code room}, {@code refuse},
     * {@code tear}, {@code rot} and the clock's steps, are not listed.
     */
    public List<Fault> faults() {
        List<String> words = ask("faults");
        List<Fault> all = new ArrayList<>();
        for (int i = 0; i + 2 < words.size(); i += 3) {
            all.add(new Fault(words.get(i), words.get(i + 1), words.get(i + 2)));
        }
        return all;
    }

    /**
     * Cuts every link between machines of different groups, in both directions. A machine in no group is alone.
     */
    @SafeVarargs
    public final void partition(List<Machine>... groups) {
        Object[] words = new Object[groups.length];
        for (int i = 0; i < groups.length; i++) {
            words[i] = groups[i].stream().map(m -> String.valueOf(m.number())).collect(Collectors.joining(","));
        }
        List<String> steps = ask("partition", words);
        steps.forEach(this::step);
    }

    /** Mends every link that is cut. */
    public void heal() {
        List<String> steps = ask("heal");
        steps.forEach(this::step);
    }

    /** Sets whether a packet can be lost. */
    public void lossy(boolean lossy) {
        ask("lossy", lossy);
    }

    /**
     * Records what happens from here on, so that {@link #reverseContinue}, {@link #undo} and the threads' {@code reverse}
     * and {@code replay} methods can move back and forward through it. False forgets the history.
     */
    public void recordHistory(boolean on) {
        ask("record history", on);
    }

    public boolean recordsHistory() {
        return truth("records history");
    }

    /** Names the current moment of the history: {@code bookmark(name, "", null)}. */
    public void bookmark(String name) {
        bookmark(name, "", null);
    }

    /**
     * Names the current moment of the history, to return to with {@link #goToBookmark}. {@link #save} saves the bookmarks with the
     * history. A bookmark of the same name is replaced. One that is ahead of the current moment is dropped when something else is
     * done from here.
     *
     * @param note what to say about it
     * @param thread the thread to look at there, or null
     */
    public void bookmark(String name, String note, EmulatedThread thread) {
        requireHistory();
        ask("bookmark", name, note, thread == null ? "" : thread.id());
    }

    /** Returns the bookmarks in the order of the history, including those ahead of the current moment. */
    public List<Bookmark> bookmarks() {
        List<String> words = ask("bookmarks");
        List<Bookmark> all = new ArrayList<>();
        for (int i = 0; i + 3 < words.size(); i += 4) {
            String thread = words.get(i + 3);
            all.add(new Bookmark(words.get(i), Long.parseLong(words.get(i + 1)), words.get(i + 2),
                    thread.isEmpty() ? Optional.empty() : Optional.of(new EmulatedThread(this, thread))));
        }
        return all;
    }

    /** Rewinds or replays to a bookmark. Returns false if there is none of this name. */
    public boolean goToBookmark(String name) {
        requireHistory();
        return truth("go to bookmark", name);
    }

    /** Removes a bookmark. Returns false if there is none of this name. */
    public boolean deleteBookmark(String name) {
        return truth("delete bookmark", name);
    }

    /** Rewinds to before the last run, change, or sequence of single steps. Returns false if there is nothing to undo. */
    public boolean undo() {
        requireHistory();
        return truth("undo");
    }

    /** Replays forward past the last undone run, change, or sequence of steps. Returns false if there is nothing to redo. */
    public boolean redo() {
        requireHistory();
        return truth("redo");
    }

    /**
     * Rewinds to the last time before now that a thread stood at one of the points, and returns that thread:
     * {@code world.reverseContinue(Point.store("Box.ready"))} rewinds to before the last write of it. Returns empty, and
     * leaves the world as it was, if none did since the history began.
     */
    public Optional<EmulatedThread> reverseContinue(Point... points) {
        return travel("reverse continue", points);
    }

    /**
     * Replays forward through rewound history to the next time that a thread stands at one of the points, and returns that
     * thread. Returns empty if none does, and the world is then at the end of its history. All threads act as they did; any
     * other action replaces what was still to come.
     */
    public Optional<EmulatedThread> replayContinue(Point... points) {
        return travel("replay continue", points);
    }

    /** Rewinds by this many steps of all threads together, or to the beginning of the history. */
    public void reverseSteps(long steps) {
        requireHistory();
        ask("reverse steps", steps);
    }

    /** Replays this many steps forward through rewound history, or to its end. */
    public void replaySteps(long steps) {
        requireHistory();
        ask("replay steps", steps);
    }

    private Optional<EmulatedThread> travel(String how, Point... points) {
        requireHistory();
        List<Object> words = new ArrayList<>();
        for (Point p : points) {
            words.addAll(List.of("", p.words().size()));
            words.addAll(p.words());
        }
        return ask(how, words.toArray()).stream().findFirst().map(t -> new EmulatedThread(this, t));
    }

    void requireHistory() {
        if (!libraries.isEmpty() || !servers.isEmpty() || !attached.isEmpty()) {
            String played = !servers.isEmpty() ? "server" : "process";
            throw new IllegalStateException("a world with a "
                    + (servers.isEmpty() && attached.isEmpty() ? "native library" : played + " that the test plays") + " cannot rewind: copy the world (World.copy) and continue from the copy");
        }
        if (!recordsHistory()) {
            throw new IllegalStateException("this world records no history: call world.recordHistory(true) first");
        }
    }

    /**
     * Runs a copy of this world once for each system call with which a program changes a file, and lets that one call return the error,
     * such as {@code "ENOSPC"} or {@code "EIO"}. With {@code "disk_full"} the disk is full from that call on. It lists the runs whose
     * outcome differs, such as a program that says "saved" although a write failed. Calls that commonly do not return the
     * error are not failed.
     *
     * @param outcome runs the world it is given and returns what matters, compared with {@code equals}. An exception or a
     *     failed assertion is an outcome too. It must depend only on its world, and is called once without a fault first.
     */
    public <O> FaultSweep<O> eachFailedSyscall(Function<? super World, ? extends O> outcome, String error) {
        return eachFailedSyscall(outcome, error, call -> true);
    }

    /** The same, only for the calls that pass this test, such as {@code call -> call.path().startsWith("/data/")}. */
    public <O> FaultSweep<O> eachFailedSyscall(
            Function<? super World, ? extends O> outcome, String error, Predicate<? super Syscall> only) {
        String how = error.equals("disk_full") ? "the disk full from the call on" : error;
        return FaultSweeps.each(this, outcome, error, call -> call.errors().contains(error) && only.test(call),
                n -> "failed " + n[0] + " of " + n[1] + " calls that change files, one per run, with " + how);
    }

    /**
     * Runs a copy of this world once for each {@code read} and {@code write} system call that transfers more than one byte, and
     * lets that one call transfer only one byte. Systems may do so at any time, mostly on sockets and pipes. It lists the runs whose
     * outcome differs, such as a program that ignores what {@code InputStream.read} returns.
     *
     * @param outcome as for {@link #eachFailedSyscall(Function, String)}
     */
    public <O> FaultSweep<O> eachShortIo(Function<? super World, ? extends O> outcome) {
        return eachShortIo(outcome, 1, call -> true);
    }

    /**
     * Runs a copy of this world and lists each time that a thread reached the point, with what {@code show} returns for the thread
     * there:
     *
     * <pre>{@code
     * world.trace(Point.method("Shop.record"), t -> t.evaluate("customer")).forEach(System.out::println);
     * }</pre>
     *
     * @param show called with the thread at the point; {@code t -> null} for nothing
     */
    public <T> List<Hit<T>> trace(Point point, Function<EmulatedThread, ? extends T> show) {
        List<Hit<T>> hits = new ArrayList<>();
        try (World copy = copy()) {
            long steps = 0;
            while (true) {
                Run run = copy.run().until(point);
                Ended ended = (hits.isEmpty() ? run : run.nextHit()).go();
                steps += ended.steps();
                if (ended.thread().isEmpty()) {
                    return List.copyOf(hits);
                }
                EmulatedThread t = ended.at();
                hits.add(new Hit<>(hits.size() + 1, t.name(), standsAt(t), steps, show.apply(t)));
            }
        }
    }

    private static String standsAt(EmulatedThread thread) {
        List<Call> calls = thread.calls();
        return calls.isEmpty() ? "?" : calls.get(0).toString();
    }

    /**
     * Runs a copy of this world once for each time that a thread reaches the point. In that run, the thread is held there until the
     * other threads are idle; then it continues, and {@code outcome} finishes the run. Choose a point where a step of the program may
     * arrive late, such as putting a message in a queue.
     *
     * @param outcome as for {@link #eachFailedSyscall(Function, String)}
     */
    public <O> DelayedHits<O> eachDelayedHit(Point point, Function<? super World, ? extends O> outcome) {
        return eachDelayedHit(point, outcome, t -> true, 100);
    }

    /**
     * The same, only for the times when the thread at the point passes the test, such as
     * {@code t -> t.evaluate("customer").equals("Dora")}, and at most so many.
     */
    public <O> DelayedHits<O> eachDelayedHit(
            Point point, Function<? super World, ? extends O> outcome, Predicate<EmulatedThread> when, int most) {
        O baseline = onACopy(outcome);
        List<DelayedHit<O>> runs = new ArrayList<>();
        Hits hits = eachHit(point, when, most, (late, thread, number, location) -> {
            long steps = late.run().hold(thread).go().steps();
            FaultRun<O> came = FaultSweeps.run(Optional.empty(), "", late, outcome);
            runs.add(new DelayedHit<>(number, thread.name(), location, came.outcome(), came.error(), steps));
        });
        return new DelayedHits<>(baseline, List.copyOf(runs), hits.cut(), hits.unreached());
    }

    /**
     * Runs a copy of this world once for each time that a thread reaches the point. In that run, {@code change} does something to the
     * thread there; then {@code outcome} finishes the run. It answers what the program does if one message is lost or arrives twice,
     * or if one call fails:
     *
     * <pre>{@code
     * world.eachAlteredHit(Point.method("Mailbox.offer"), t -> t.forceReturn(true), outcome);
     * world.eachAlteredHit(Point.method("Orders.receive"), t -> t.repeatCall(), outcome);
     * world.eachAlteredHit(Point.method("Pool.execute"), t -> t.throwException("java.lang.IllegalStateException", null), outcome);
     * }</pre>
     *
     * @param outcome as for {@link #eachFailedSyscall(Function, String)}
     */
    public <O> AlteredHits<O> eachAlteredHit(
            Point point, Consumer<? super EmulatedThread> change, Function<? super World, ? extends O> outcome) {
        return eachAlteredHit(point, change, outcome, t -> true, 100);
    }

    /** The same, only for the times when the thread at the point passes the test, and at most so many. */
    public <O> AlteredHits<O> eachAlteredHit(Point point, Consumer<? super EmulatedThread> change,
            Function<? super World, ? extends O> outcome, Predicate<EmulatedThread> when, int most) {
        O baseline = onACopy(outcome);
        List<AlteredHit<O>> runs = new ArrayList<>();
        Hits hits = eachHit(point, when, most, (copy, thread, number, location) -> {
            Optional<String> name = thread.name();
            change.accept(thread);
            FaultRun<O> came = FaultSweeps.run(Optional.empty(), "", copy, outcome);
            runs.add(new AlteredHit<>(number, name, location, came.outcome(), came.error()));
        });
        return new AlteredHits<>("one hit altered", baseline, List.copyOf(runs), hits.cut(), hits.unreached());
    }

    /**
     * Runs a copy of this world once for each time a thread waits in {@code Object.wait} or {@code LockSupport.park}. In that run the
     * wait ends at once for no reason; then {@code outcome} finishes the run. Java allows such a wake-up at any time, so every wait
     * belongs in a loop that checks its condition and the time that is left. Waits inside the JDK count too when the program called
     * it: for a lock, a condition, a queue, a future.
     *
     * @param outcome as for {@link #eachFailedSyscall(Function, String)}
     */
    public <O> AlteredHits<O> eachSpuriousWakeup(Function<? super World, ? extends O> outcome) {
        return spuriousWakeups(outcome, c -> true, "", 100);
    }

    /** The same, only for the waits whose innermost method outside the JDK is in this package or class, and at most so many. */
    public <O> AlteredHits<O> eachSpuriousWakeup(Function<? super World, ? extends O> outcome, String packageName, int most) {
        return spuriousWakeups(outcome, isIn(packageName), " in " + packageName, most);
    }

    private <O> AlteredHits<O> spuriousWakeups(
            Function<? super World, ? extends O> outcome, Predicate<Call> in, String where, int most) {
        String none = "no thread waited" + where + " in Object.wait or LockSupport.park";
        Function<EmulatedThread, Optional<Call>> waits = t -> waitsFor(t).filter(in);
        return eachCall("one spurious wake-up", Point.blocks(), waits, EmulatedThread::spuriousWakeup, outcome, most, none);
    }

    /**
     * Runs a copy of this world once for each time the program reads the wall clock. In that run somebody sets the clock forward or
     * back just before; then {@code outcome} finishes the run. A lease, a token's end, a cache's entry or an id made of the time
     * must bear that.
     *
     * <p>The clock keeps the change, as after a correction by hand or by NTP. {@code System.nanoTime}, timeouts and
     * {@code Thread.sleep} don't go by this clock. Reads by the JDK or the JVM for itself are left out.
     *
     * @param by a negative one sets the clock back
     * @param outcome as for {@link #eachFailedSyscall(Function, String)}. Leave out what shows the time.
     */
    public <O> AlteredHits<O> eachClockShift(Duration by, Function<? super World, ? extends O> outcome) {
        return clockShifts(by, outcome, c -> true, "", 100);
    }

    /** The same, only for the reads whose innermost method outside the JDK is in this package or class, and at most so many. */
    public <O> AlteredHits<O> eachClockShift(
            Duration by, Function<? super World, ? extends O> outcome, String packageName, int most) {
        return clockShifts(by, outcome, isIn(packageName), " in " + packageName, most);
    }

    private <O> AlteredHits<O> clockShifts(
            Duration by, Function<? super World, ? extends O> outcome, Predicate<Call> in, String where, int most) {
        if (by.isZero()) {
            throw new IllegalArgumentException("the clock has to be shifted by more or less than 0");
        }
        String change = "the wall clock shifted by " + by + " at one read each";
        Function<EmulatedThread, Optional<Call>> reads = t -> readsTheClockFor(t).filter(in);
        String none = "no thread read the wall clock" + where;
        return eachCall(change, Point.text("clock(real)"), reads, t -> t.machine().shiftWallClock(by), outcome, most, none);
    }

    /** A run for each hit of a point where a thread has such a call, which is then where it is said to stand. */
    private <O> AlteredHits<O> eachCall(String what, Point point, Function<EmulatedThread, Optional<Call>> of,
            Consumer<EmulatedThread> change, Function<? super World, ? extends O> outcome, int most, String none) {
        O baseline = onACopy(outcome);
        List<AlteredHit<O>> runs = new ArrayList<>();
        Hits hits = eachHit(point, t -> of.apply(t).isPresent(), most, (copy, thread, number, location) -> {
            Optional<String> name = thread.name();
            String at = of.apply(thread).map(Call::toString).orElse(location);
            change.accept(thread);
            FaultRun<O> came = FaultSweeps.run(Optional.empty(), "", copy, outcome);
            runs.add(new AlteredHit<>(number, name, at, came.outcome(), came.error()));
        });
        Optional<String> unreached = runs.isEmpty() ? Optional.of(none) : Optional.empty();
        return new AlteredHits<>(what, baseline, List.copyOf(runs), hits.cut(), unreached);
    }

    private static Predicate<Call> isIn(String packageName) {
        return c -> c.className().equals(packageName) || c.className().startsWith(packageName + ".");
    }

    /**
     * The innermost call outside the JDK of a thread that reads the wall clock for it. Not if a class of the JDK's is only being
     * initialized: {@code java.time.Clock} reads the clock for itself then.
     */
    private static Optional<Call> readsTheClockFor(EmulatedThread thread) {
        List<Call> calls = thread.calls();
        // On macOS the JVM reads this clock for a wait with a timeout as well.
        if (calls.isEmpty() || !Set.of("java.lang.System.currentTimeMillis", "jdk.internal.misc.VM.getNanoTimeAdjustment")
                .contains(calls.get(0).className() + "." + calls.get(0).method())) {
            return Optional.empty();
        }
        Predicate<Call> isOwn = c -> !c.className().isEmpty() && !isOfTheJdk(c.className());
        Optional<Call> first = calls.stream()
                .filter(c -> isOwn.test(c) || c.toString().startsWith("initialization of ")).findFirst();
        return first.filter(isOwn);
    }

    /** The innermost call outside the JDK of a thread in a wait that can end for no reason. In JDK 17 the native method is wait. */
    private static Optional<Call> waitsFor(EmulatedThread thread) {
        List<Call> calls = thread.calls();
        if (calls.isEmpty()) {
            return Optional.empty();
        }
        String in = calls.get(0).className() + "." + calls.get(0).method();
        boolean canEnd = Set.of("java.lang.Object.wait0", "java.lang.Object.wait", "jdk.internal.misc.Unsafe.park").contains(in);
        return calls.stream().filter(c -> canEnd && !c.className().isEmpty() && !isOfTheJdk(c.className())).findFirst();
    }

    /**
     * Runs a copy of this world for each other order of the two accesses of a race, and lists what the program came to. It tells
     * whether an entry of {@link #races} does harm:
     *
     * <pre>{@code
     * world.recordHistory(true);
     * world.detectRaces("org.example");
     * world.run().go();
     * for (Race race : world.races()) {
     *     System.out.println(world.tryRace(race, w -> { w.run().go(); return w.machines().get(0).console(); }));
     * }
     * }</pre>
     *
     * In each run, one thread is held right before its access, and the others go on: until one has done the other access, or until
     * they all wait. Then {@code outcome} runs the rest. On ARM and POWER, the store is also deferred, and the load returns an older
     * value. A handful of runs, so no search: a race that does harm only together with a second one isn't shown.
     *
     * @param race an entry from a run of this world while it recorded its history, or from a plain {@code run().go()} of a copy of
     *     this world. For another run, {@link TriedOrder#unreached} says so.
     * @param outcome as for {@link #eachFailedSyscall(Function, String)}
     */
    public <O> TriedRace<O> tryRace(Race race, Function<? super World, ? extends O> outcome) {
        if (race.first().op() == Race.Op.CALL) {
            throw new IllegalArgumentException("tryRace takes races of fields and lost updates, not calls: try the entries of "
                    + "lostUpdates(), or eachDelayedHit with a line within the method");
        }
        return new TriedRace<>(race, quietly(outcome), Orders.of(this, race, outcome));
    }

    /** The same for an update that can be lost: the thread is held between its load and its store. */
    public <O> TriedRace<O> tryRace(LostUpdate update, Function<? super World, ? extends O> outcome) {
        return new TriedRace<>(update, quietly(outcome), Orders.of(this, update, outcome));
    }

    private <O> O quietly(Function<? super World, ? extends O> outcome) {
        return onACopy(copy -> {
            copy.detectRaces(false);
            return outcome.apply(copy);
        });
    }

    /** The steps since the world began. */
    long stepsDone() {
        return Long.parseLong(ask("steps done").get(0));
    }

    private <O> O onACopy(Function<? super World, ? extends O> outcome) {
        try (World copy = copy()) {
            return outcome.apply(copy);
        }
    }

    private interface OneHit {
        /** The world is a copy of its own, and the thread is that copy's. */
        void happens(World copy, EmulatedThread thread, int number, String location);
    }

    /** Whether there were more hits than so many, and why there was none. */
    private record Hits(boolean cut, Optional<String> unreached) {}

    private Hits eachHit(Point point, Predicate<EmulatedThread> when, int most, OneHit hit) {
        int runs = 0;
        try (World walks = copy()) {
            for (int number = 1; ; number++) {
                Run run = walks.run().until(point);
                Ended ended = (number == 1 ? run : run.nextHit()).go();
                if (ended.thread().isEmpty()) {
                    Stream<String> why = Stream.concat(Stream.of("the point was not reached"), ended.diagnostics().stream());
                    return new Hits(false, number == 1 ? Optional.of(why.collect(Collectors.joining("; "))) : Optional.empty());
                }
                EmulatedThread at = ended.at();
                if (!when.test(at)) {
                    continue;
                }
                if (runs++ == most) {
                    return new Hits(true, Optional.empty());
                }
                try (World copy = walks.copy()) {
                    hit.happens(copy, new EmulatedThread(copy, at.id()), number, standsAt(at));
                }
            }
        }
    }

    /** The same with so many bytes, only for the calls that pass this test. */
    public <O> FaultSweep<O> eachShortIo(Function<? super World, ? extends O> outcome, int count, Predicate<? super Syscall> only) {
        if (count < 1) {
            throw new IllegalArgumentException("count " + count + ": at least 1");
        }
        return FaultSweeps.each(this, outcome, "short " + count, only, n -> "cut " + n[0] + " of " + n[1]
                + " reads and writes short, one per run, to " + count + (count == 1 ? " byte" : " bytes"));
    }

    /**
     * A server that the test plays, listening on this port of a new machine: the program connects to {@link Server#address},
     * and the handlers of the {@link Server} reply. A world with one cannot rewind: copy the world and continue from the copy.
     */
    public Server server(int port) {
        return server(port, machine("server"));
    }

    /** The same on this machine. */
    public Server server(int port, Machine machine) {
        return Server.listen(this, machine, port);
    }

    /**
     * Connects to a server that listens on this port of the world's only machine, with the test as the client. Time stands still
     * meanwhile. Run the world until the server listens first.
     *
     * @throws KernelException if nobody takes the connection; it says which ports are open
     */
    public Client connectClient(int port) {
        List<Machine> machines = machines();
        if (machines.size() != 1) {
            throw new IllegalArgumentException("the world has " + machines.size() + " machines; pass the one with the server");
        }
        return connectClient(port, machines.get(0));
    }

    /** The same for a server on this machine. */
    public Client connectClient(int port, Machine machine) {
        return Client.connect(this, machine, port);
    }

    /**
     * An independent copy of this world in its current state. It uses the same functions of each {@link NativeLibrary}. It cannot
     * go on with one that waits for a call of Java ({@link JavaCall}): copy the world before or after that call.
     */
    public World copy() {
        World copy = new World(ask("copy"));
        libraries.forEach((process, all) -> copy.libraries.put(process, new ArrayList<>(all)));
        copy.left.putAll(left);
        copy.watch = watch == null ? null : watch.copy();
        waiting.forEach((thread, all) -> copy.left.merge(thread, all.size(), Integer::sum));
        servers.values().forEach(s -> s.follow(copy));
        follows.values().forEach(f -> f.accept(copy));
        return copy;
    }

    /**
     * The test plays this scripted process: every run calls {@code act} when the process has been woken from its wait
     * ({@link ScriptedProcess#waitOn}), and then goes on. The process wakes by a step of its own, as soon as what it waits for is
     * there and before any time goes by, so an answer that is due comes before a timeout that would give up on it. {@code act}
     * has to take what woke the process (accept the connection, read the bytes), or the process is woken for the same again at
     * once:
     *
     * <pre>{@code
     * ScriptedProcess echo = world.machine("echo").scriptedProcess("echo");
     * OpenFile listener = echo.listen(7000);
     * OpenFile watcher = echo.watcher();
     * echo.act(Act.watch(watcher, listener));
     * echo.waitOn(watcher);
     * world.attach(echo, () -> {
     *     for (OpenFile file : echo.woken()) {
     *         if (file.equals(listener)) {
     *             echo.act(Act.watch(watcher, echo.act(Act.accept(listener))));
     *             continue;
     *         }
     *         byte[] data = echo.act(Act.read(file, 1000));
     *         if (data.length > 0) {
     *             echo.act(Act.write(file, data));
     *         } else {
     *             echo.act(Act.close(file));
     *         }
     *     }
     * });
     * }</pre>
     *
     * <p>{@link #server} does this for a TCP server. Each run also calls {@code act} once when it begins, for what single steps
     * woke. A copy of the world has the process with nothing attached; see
     * {@link #attach(ScriptedProcess, Runnable, Consumer)}. A world with something attached cannot rewind ({@link #undo},
     * {@link #reverseContinue}): keep a copy and go on from that.
     */
    public void attach(ScriptedProcess process, Runnable act) {
        if (servers.containsKey(process.id)) {
            throw new IllegalArgumentException(process + " is a server that the test plays already");
        }
        attached.put(process.id, act);
        follows.remove(process.id);
    }

    /**
     * The same for a world that is copied: {@code follow} is called with each copy ({@link #copy}), to attach to the copy's
     * process whatever plays it there, with a copy of the test's own state.
     */
    public void attach(ScriptedProcess process, Runnable act, Consumer<? super World> follow) {
        attach(process, act);
        follows.put(process.id, follow);
    }

    void add(String process, NativeLibrary library) {
        ask("plays library", process, library.name());
        libraries.computeIfAbsent(process, p -> new ArrayList<>()).add(library);
    }

    /** Does the native method or C function that the thread is in. False if it is in none, or a test does it by hand. */
    boolean play(EmulatedThread thread) {
        Optional<NativeCall> found = thread.nativeCall();
        if (found.isEmpty()) {
            return false;
        }
        NativeCall call = found.get();
        List<NativeLibrary> all = libraries.getOrDefault(thread.process().id, List.of());
        if (call.isDone()) {
            Deque<JavaCall> of = waiting.getOrDefault(thread.id(), new ArrayDeque<>());
            if (of.isEmpty()) {
                if (left.getOrDefault(thread.id(), 0) > 0) {
                    throw new IllegalStateException(call + " waits for Java in a function of the test, which a copy of a world cannot"
                            + " go on with: copy the world before or after the call");
                }
                return false;
            }
            JavaCall java = of.pop();
            NativeCall.Outcome outcome = java.goOn(call.outcome());
            finish(call, outcome);
            return true;
        }
        if (call.isLookup()) {
            Optional<Boolean> has = all.stream().flatMap(l -> l.has(call).stream()).max(Boolean::compare);
            // Without a word of the test's the C library has its own function, or the run stops if that isn't built in.
            ask("native", thread.id(), "has", has.map(String::valueOf).orElse(call.library().equals("c") ? "" : "false"));
            return true;
        }
        NativeFunction function = all.stream().flatMap(l -> l.function(call).stream()).findFirst().orElseThrow(
                () -> new NotModelledException(call.name() + ": no NativeLibrary of the process has a function for it"));
        finish(call, NativeCall.Outcome.of(() -> function.call(call)));
        return true;
    }

    private void finish(NativeCall call, NativeCall.Outcome outcome) {
        if (outcome.exception() != null) {
            call.throwException(outcome.exception());
        } else if (outcome.value() instanceof JavaCall java) {
            waiting.computeIfAbsent(call.thread().id(), t -> new ArrayDeque<>()).push(java);
        } else {
            if (call.thread().nativeCall().isEmpty()) {
                throw new IllegalStateException("the function for " + call
                        + " returned while Java runs: it has to return what invoke(...) gives it");
            }
            call.returnValue(outcome.value());
        }
    }

    /**
     * Returns what differs from an earlier copy of this world ({@link #copy}), found by comparing the two, as JSON:
     * <ul>
     *   <li>{@code cells}: values in memory that changed, each with {@code of} (machine, process), {@code at},
     *       {@code size}, {@code name} (as {@code Till.balance}), {@code before} and {@code after} as numbers, and
     *       {@code before_shown} and {@code after_shown} as text by the kind of the value: {@code 3}, {@code true},
     *       {@code null}, {@code "closed"} or {@code shop.Till@179784}. At most 1000 are named; {@code cells_in_all}
     *       counts them all.
     *   <li>{@code created}: objects that are new, each with {@code of}, {@code at} and {@code name}; {@code created_in_all}
     *       counts them.
     *   <li>{@code threads}: a pair for each thread that began, ended or went on: the thread, and {@code "Began"},
     *       {@code "Ended"} or {@code {"Went": [from, to]}} with the two places as {@code shop.Till.pay:15}.
     *   <li>{@code console}: a pair for each machine that printed: its number, and the text.
     *   <li>{@code monitors}, {@code files} and {@code sockets}: what is owned, stored and connected differently, each with
     *       {@code machine}, {@code name}, {@code before}, {@code after} and {@code shown}.
     * </ul>
     * A store that still waits in a thread's store buffer isn't in memory, and so isn't a change yet.
     */
    public String changesSince(World before) {
        return changes(before).get(0);
    }

    /** Returns {@link #changesSince} as lines of text, such as {@code shop.Till@489832.balance = 3 (was 0)}. */
    public String changesShown(World before) {
        return changes(before).get(1);
    }

    private List<String> changes(World before) {
        try {
            return ask("changes", before.number);
        } finally {
            java.lang.ref.Reference.reachabilityFence(before);
        }
    }

    /** What runs of this world do wherever the script leaves a choice, unless they are given a policy of their own. */
    public Policy policy() {
        return Policy.parse(ask("policy").get(0));
    }

    /** Sets it for all runs from now on. It goes with a copy and is saved with the world, but isn't part of the world's state. */
    public void setPolicy(Policy policy) {
        ask("set policy", policy.toString());
    }

    /**
     * Notes from now on, for each step, who stored to which address and which objects it made, so that {@link #lastWriter}
     * and {@link #allocationSite} can answer; or with {@code false} stops, and forgets what was noted. The notes lie beside the
     * world: an observed world takes the same steps as one that isn't, and is the same as it for {@link #stateEquals}. It runs
     * a little slower, because each store and each new object is noted.
     */
    public void observe(boolean on) {
        ask("observe", on);
    }

    public boolean observed() {
        return truth("observed");
    }

    /**
     * Returns the step that last stored to the value at an address of the machine's first process, if the world was
     * observed then. {@link AbstractProcess#addressOf} gives the address of a field or an element, and
     * {@link #changesSince} gives that of each value that changed.
     */
    public Optional<Origin> lastWriter(Machine machine, long address) {
        return origin("origin", machine, address);
    }

    /** Returns the step that made the object at an address, as {@link #lastWriter} does. */
    public Optional<Origin> allocationSite(Machine machine, long address) {
        return origin("birth", machine, address);
    }

    private Optional<Origin> origin(String what, Machine machine, long address) {
        List<String> found = ask(what, machine.number() + "/0", address);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        EmulatedThread thread = found.get(0).isEmpty() ? null : new EmulatedThread(this, found.get(0));
        return Optional.of(new Origin(thread, Long.parseLong(found.get(1)), found.get(2)));
    }

    /** Gives the object at an address of the machine's first process a name; an empty name removes it. */
    public void tag(Machine machine, long address, String name) {
        ask("tag", machine.number() + "/0", address, name);
    }

    /** Returns the names given with {@link #tag}, each as {@code machine/process address name}. */
    public List<String> tags() {
        List<String> words = ask("tags");
        List<String> all = new ArrayList<>();
        for (int i = 0; i + 2 < words.size(); i += 3) {
            all.add(words.get(i) + " " + words.get(i + 1) + " " + words.get(i + 2));
        }
        return all;
    }

    /**
     * Compiles Java expressions, those of {@link EmulatedThread#evaluate(int, String)}, with this copy of the Eclipse compiler for Java:
     * the jar {@code org.eclipse.jdt:ecj}, version 3.47.0. It runs in an emulated machine of its own, on the JDK of the program.
     *
     * <p>Without this call, the jar is taken from where the environment variable {@code DETERMINO_ECJ} points, or from Maven's local
     * repository.
     */
    public static void useExpressionCompiler(Path jar) {
        Native.answer(0, "use expression compiler", jar.toString());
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

    /**
     * The world that a file describes: machines with their class paths, options, environment and files, as JSON. Paths in it are
     * relative to the file. Its format is in {@code docs/reference/world-file.md}:
     *
     * <pre>{@code
     * {"format": 1, "machines": [{"main": "Main", "class_path": ["classes"], "memory": "arm"}]}
     * }</pre>
     */
    public static World fromFile(Path file) {
        return fromFile(file, Map.of());
    }

    /**
     * The same, with settings that override those of the file's only machine, by the names that the file has for them, such as
     * {@code Map.of("memory", "x86")}. A value is a {@code String}, {@code Boolean}, {@code Integer}, {@code Long}, {@code List} or
     * {@code Map}, as in the file.
     */
    public static World fromFile(Path file, Map<String, ?> settings) {
        return new World(Native.answer(0, "fromFile", file.toAbsolutePath().toString(), json(settings)));
    }

    private static String json(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map.entrySet().stream().map(e -> json(String.valueOf(e.getKey())) + ":" + json(e.getValue())).collect(Collectors.joining(",", "{", "}"));
        }
        if (value instanceof List<?> list) {
            return list.stream().map(World::json).collect(Collectors.joining(",", "[", "]"));
        }
        if (value instanceof Boolean || value instanceof Integer || value instanceof Long) {
            return value.toString();
        }
        if (!(value instanceof CharSequence || value instanceof Path)) {
            throw new IllegalArgumentException("no value of a world file: " + value);
        }
        StringBuilder text = new StringBuilder("\"");
        for (char c : value.toString().toCharArray()) {
            text.append(c < ' ' || c == '"' || c == '\\' ? String.format("\\u%04x", (int) c) : String.valueOf(c));
        }
        return text.append('"').toString();
    }

    /**
     * The world that a function makes. The first call runs the function and keeps the world in a file; later calls, also in
     * other processes, read that file:
     *
     * <pre>{@code
     * static World started() {
     *     return World.cached("shop", () -> {
     *         World world = new World();
     *         world.java("build/classes", "shop.Server").start();
     *         world.run().until(Point.outputs("ready")).go().at();
     *         return world;
     *     });
     * }
     * }</pre>
     *
     * <p>The function runs again when any of its inputs change: determino, the JDK, the files given to {@link #java(String, String)}
     * and {@link Machine#java}, the class that the function is written in, the name, and {@code of}. <strong>Anything else that it
     * uses must be in {@code of}</strong>, such as a variable from outside, the contents of a file that it reads itself, or the
     * version of another class that it calls. They count by their {@code toString}.
     *
     * <p>A world from a file is in the state in which it was saved; its machines are in {@link #machines}. A world with a
     * {@link Server} or a {@link NativeLibrary} cannot be kept, since a file does not hold the test's code: add them to the world
     * that this method returns.
     *
     * <p>The files are in the user's cache directory, or in the directory that the environment variable {@code DETERMINO_CACHE} names.
     * If that is {@code off}, nothing is kept. Only you can read them, because they hold everything that the program had in memory.
     *
     * @param name tells apart the functions that are written in the same class
     */
    public static World cached(String name, java.util.function.Supplier<World> make, Object... of) {
        return Cached.world(name, make, of);
    }

    void requireNoCode() {
        if (!servers.isEmpty() || !attached.isEmpty() || !libraries.isEmpty()) {
            throw new IllegalStateException("cannot keep a world with a server, an attached process or a native library of the test: a file does not hold"
                    + " their code. Add them to the world that `cached` returns");
        }
    }

    /** Whether the entire state of the two worlds is the same. */
    public boolean stateEquals(World other) {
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
     * A run by a {@link Policy}. By default the first thread that can run does so for a while, then the next. If no thread can
     * run, the machines' own steps happen (pending stores, the disk, packets), and then time advances.
     */
    public final class Run {
        private static final Pattern PATTERN = Pattern.compile("[*?]|\\[.+\\]");

        private record Stop(String threads, Point point) {}

        private final List<Stop> stops = new ArrayList<>();
        private final List<Stop> holdAt = new ArrayList<>();
        private String hold = "";
        private final List<String> holdNamed = new ArrayList<>();
        private String only = "";
        /** As text; {@code -}: the world's own. */
        private String policy = "-";
        private long maxSteps = 1_000_000_000;
        /** In nanoseconds. */
        private long time = Long.MAX_VALUE;
        private boolean usesUpTime;
        private final Map<Integer, Long> drift = new HashMap<>();
        private boolean arrives = true;
        private boolean disk = true;
        private boolean again;
        /** Only this thread passes the point that it stands at. */
        private EmulatedThread past;
        private Predicate<EmulatedThread> when;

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

        /**
         * Holds the live threads with one of these names. A pattern such as {@code hold("pool-*")} holds every thread whose
         * name matches, including threads that start during the run, such as the workers of a thread pool: {@code *} stands
         * for any characters, {@code ?} for one, and {@code [abc]} for one of these.
         *
         * @throws IllegalArgumentException if no live thread has a name that isn't a pattern; the message lists the names
         */
        public Run hold(String... names) {
            List<EmulatedThread> live = threads();
            for (String name : names) {
                if (PATTERN.matcher(name).find()) {
                    holdNamed.add(name);
                    continue;
                }
                EmulatedThread[] named =
                        live.stream().filter(t -> t.name().orElse("").equals(name)).toArray(EmulatedThread[]::new);
                if (named.length == 0) {
                    TreeSet<String> all = new TreeSet<>();
                    live.forEach(t -> t.name().ifPresent(all::add));
                    throw new IllegalArgumentException(
                            name + ": expected the name of a live thread (" + String.join(", ", all) + "), or a pattern");
                }
                hold(named);
            }
            return this;
        }

        /**
         * A thread that stands at one of the points now passes it, and stops the run when it reaches a point the next
         * time. Without this, such a thread ends the run at once, after 0 steps.
         */
        public Run nextHit() {
            again = true;
            return this;
        }

        /** All threads except these do not run. */
        public Run only(EmulatedThread... threads) {
            only = (only + " " + numbers(threads)).strip();
            return this;
        }

        /** What this run does wherever nothing else says it, in place of the world's own policy. */
        public Run policy(Policy policy) {
            this.policy = policy.toString();
            return this;
        }

        /**
         * Makes the run legal but unusual, as this seed has it: threads take turns in a random order for random lengths,
         * stores and network data arrive late and in pieces, reads and writes transfer only a part, and waits end early or
         * late. A correct program still completes. The same seed on the same world gives the same run.
         */
        public Run chaos(long seed) {
            return policy(Policy.chaos(seed));
        }

        /**
         * The maximum number of steps in total, defaulting to about half a minute if not specified: a thread can spin
         * for what never comes.
         */
        public Run maxSteps(long steps) {
            maxSteps = steps;
            return this;
        }

        /** The run goes on for as many steps as it takes. Methods with a parameter {@code maxSteps} take {@link Long#MAX_VALUE} for that. */
        public Run noStepLimit() {
            return maxSteps(Long.MAX_VALUE);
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
         * The clocks of this machine run fast while time advances in this run, by this many parts per million, or slow if
         * negative: 100 gains 8.64 seconds a day.
         */
        public Run drift(Machine machine, double ppm) {
            if (!(ppm > -1_000_000 && ppm <= 1_000_000)) {
                throw new IllegalArgumentException(ppm + ": expected parts per million, above -1,000,000 and up to 1,000,000");
            }
            drift.put(machine.number(), Math.round(ppm * 1000));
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
         * A thread that reaches one of these points stands still from then on, and the others go on. {@link Ended#held} lists
         * these threads.
         */
        public Run holdAt(Point... points) {
            Stream.of(points).forEach(p -> holdAt.add(new Stop("", p)));
            return this;
        }

        /** The same for one thread. */
        public Run holdAt(EmulatedThread thread, Point... points) {
            Stream.of(points).forEach(p -> holdAt.add(new Stop(thread.id(), p)));
            return this;
        }

        /**
         * Asked of each thread that reaches a point of {@link #until} or {@link #holdAt}: if it returns false, the thread
         * passes the point. So a point can depend on values:
         *
         * <pre>{@code
         * world.run().until(Point.method("Shop.record")).when(t -> t.evaluate("customer").equals("Dora")).go();
         * }</pre>
         */
        public Run when(Predicate<EmulatedThread> condition) {
            when = condition;
            return this;
        }

        Run past(EmulatedThread thread) {
            past = thread;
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
            List<EmulatedThread> passes = again ? threads() : this.past == null ? List.of() : List.of(this.past);
            // A point of `until` comes first where a thread stands at one of each.
            List<Stop> points = Stream.concat(stops.stream(), holdAt.stream()).toList();
            List<EmulatedThread> held = new ArrayList<>();
            long steps = 0;
            long gone = 0;
            String since = machines().stream().map(m -> Long.toString(m.clock().cycles())).collect(Collectors.joining(" "));
            Map<EmulatedThread, Long> byThread = new LinkedHashMap<>();
            // What single steps brought.
            List.copyOf(servers.values()).forEach(Server::serve);
            List.copyOf(attached.values()).forEach(Runnable::run);
            String rates = machines().stream().map(m -> Long.toString(drift.getOrDefault(m.number(), 0L))).collect(Collectors.joining(" "));
            while (true) {
                String past = numbers(passes.toArray(EmulatedThread[]::new));
                String still = (hold + " " + numbers(held.toArray(EmulatedThread[]::new))).strip();
                List<Object> words = new ArrayList<>(List.of(still, String.join("\n", holdNamed), only, policy,
                        Math.max(maxSteps - steps, 0), time, since, rates, usesUpTime, arrives, disk, past));
                words.addAll(watch == null ? List.of("", "") : watch.words());
                for (Stop s : points) {
                    words.addAll(List.of(s.threads, s.point.words().size()));
                    words.addAll(s.point.words());
                }
                List<String> ended = ask("run", words.toArray());
                boolean isServed = ended.get(0).equals("scripted");
                Ended.Reason reason = isServed ? Ended.Reason.LIMIT : Ended.Reason.valueOf(ended.get(0).toUpperCase(Locale.ROOT));
                steps += Long.parseLong(ended.get(1));
                gone += Long.parseLong(ended.get(2));
                int calls = 7 + Integer.parseInt(ended.get(6));
                if (watch != null) {
                    watch.add(World.this, ended.subList(7, calls));
                }
                Set<EmulatedThread> went = new HashSet<>();
                for (int i = calls; i + 1 < ended.size(); i += 2) {
                    EmulatedThread t = new EmulatedThread(World.this, ended.get(i));
                    went.add(t);
                    byThread.merge(t, Long.parseLong(ended.get(i + 1)), Long::sum);
                }
                // Those that took steps have left where they stood.
                passes = passes.stream().filter(t -> !went.contains(t)).toList();
                Optional<EmulatedThread> thread =
                        Optional.of(ended.get(3)).filter(t -> !t.isEmpty()).map(t -> new EmulatedThread(World.this, t));
                if (isServed) {
                    String woken = thread.orElseThrow().process().id;
                    Server server = servers.get(woken);
                    if (server != null) {
                        server.serve();
                    } else if (attached.containsKey(woken)) {
                        attached.get(woken).run();
                    } else {
                        throw new IllegalStateException(thread.get() + " was woken from its wait, but nothing is attached to its process:"
                                + " call world.attach(process, act), in a copy of a world too");
                    }
                    if (steps < maxSteps) {
                        continue;
                    }
                    thread = Optional.empty();
                }
                if (reason == Ended.Reason.NATIVE_CALL && play(thread.orElseThrow())) {
                    if (steps < maxSteps) {
                        continue;
                    }
                    reason = Ended.Reason.LIMIT;
                    thread = Optional.empty();
                }
                if (reason == Ended.Reason.REACHED && when != null && !when.test(thread.orElseThrow())) {
                    passes = Stream.concat(passes.stream(), thread.stream()).toList();
                    if (steps < maxSteps) {
                        continue;
                    }
                    return new Ended(Ended.Reason.LIMIT, Optional.empty(), Optional.empty(), steps, byThread, held,
                            Duration.ofNanos(gone), List.of());
                }
                if (reason == Ended.Reason.REACHED && Integer.parseInt(ended.get(4)) >= stops.size()) {
                    held.add(thread.orElseThrow());
                    if (steps < maxSteps) {
                        continue;
                    }
                    return new Ended(Ended.Reason.LIMIT, Optional.empty(), Optional.empty(), steps, byThread, held,
                            Duration.ofNanos(gone), List.of());
                }
                Optional<Point> point =
                        Optional.of(ended.get(4)).filter(p -> !p.isEmpty()).map(p -> stops.get(Integer.parseInt(p)).point);
                Stream<String> owed = reason == Ended.Reason.REACHED ? Stream.of() : servers.values().stream().flatMap(s -> s.diagnostics().stream());
                List<String> diagnostics = Stream.concat(ended.get(5).lines(), owed).toList();
                return new Ended(reason, thread, point, steps, byThread, held, Duration.ofNanos(gone), diagnostics);
            }
        }

        /**
         * Lets this much time go by on all machines, and runs the program meanwhile. Time stops at each event on the way
         * ({@link #pendingEvents}): threads run as in {@link #go}, and time goes on when nothing else can happen. At the end, the
         * clocks of all machines have advanced by this much, unless the run ended early: see {@link Ended#reason}. Where a machine
         * has a {@linkplain Machine.Settings#pace pace}, the run ends as {@code TIME} if one of its threads was still running.
         */
        public Ended advanceTime(Duration time) {
            usesUpTime = true;
            Ended ended = maxTime(time).go();
            if (ended.reason() != Ended.Reason.IDLE && ended.reason() != Ended.Reason.TIME) {
                return ended;
            }
            return new Ended(ended.reason(), ended.thread(), ended.point(), ended.steps(), ended.stepsByThread(), ended.held(), time, ended.diagnostics());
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
