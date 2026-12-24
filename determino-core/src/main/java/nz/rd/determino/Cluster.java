package nz.rd.determino;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
import nz.rd.determino.internal.engine.Body;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Explorer;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Bridge;
import nz.rd.determino.internal.sandbox.Machine;
import nz.rd.determino.internal.sandbox.Nodes;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;

/**
 * Several programs, the nodes, in one run, with one clock and one schedule. Each node has its own classes (its own
 * statics) and its own disk; they share no object. The <em>harness</em> is test code that the sandbox doesn't
 * rewrite, run as the run's first thread: it starts the nodes, talks to them, cuts links, crashes and restarts them,
 * and looks at them. A cluster takes every option a {@link Scenario} does ({@link Sandbox}), for the whole run.
 *
 * <pre>{@code
 * Cluster c = Cluster.of(Counter.class).node("svc", "examples.nodes.Counter", "serve", "sync");
 * Outcome o = c.run(Oracle.usual(), h -> {
 *     h.start("svc");
 *     h.send("svc", "inc");
 *     h.emit(h.receive());
 *     h.powerOff("svc");                    // the host of that name: its nodes die, unsynced writes may be lost
 *     h.start("svc");                       // fresh classes, the same disk
 *     h.emit(String.valueOf(h.peek("svc", "examples.nodes.Counter", "applied")));
 * });
 * }</pre>
 */
public final class Cluster extends Sandbox<Cluster> {
    /**
     * What the harness does: test code that the sandbox doesn't rewrite, run as the run's first thread, under the
     * node name {@code "harness"}. It acts on the nodes through its {@link Control}. The run ends when it returns (and
     * {@link Control#also}'s threads have), whatever the nodes are still doing: to have a node finish, wait for it.
     */
    public interface Harness {
        void run(Control control) throws Exception;
    }

    /**
     * A node: its name, the host it runs on, what its first thread runs each time it starts, and the system properties
     * and environment variables it has over the cluster's own. Immutable.
     *
     * <pre>{@code
     * Cluster.of(Store.class)
     *     .node(Node.of("a", "com.example.Store", "serve").host("box").property("store.id", "1"))
     *     .node(Node.of("b", "com.example.Store", "serve").host("box").property("store.id", "2"));
     * }</pre>
     */
    public static final class Node {
        final String name;
        final String host;
        final String className;
        final String method;
        final Object[] args;
        final Map<String, String> properties;
        final Map<String, String> env;

        private Node(
                String name,
                String host,
                String className,
                String method,
                Object[] args,
                Map<String, String> properties,
                Map<String, String> env) {
            this.name = name;
            this.host = host;
            this.className = className;
            this.method = method;
            this.args = args;
            this.properties = properties;
            this.env = env;
        }

        /**
         * A node called {@code name}, on a host of its own (called the same), whose first thread runs this static method
         * each time it starts, with these arguments (plain data, copied).
         */
        public static Node of(String name, String className, String method, Object... args) {
            if (name.equals("harness")) {
                throw new IllegalArgumentException(
                        "\"harness\" is the harness's own node: call the node something else");
            }
            return new Node(
                    name,
                    name,
                    java.util.Objects.requireNonNull(className),
                    java.util.Objects.requireNonNull(method),
                    Bridge.copyAll(args),
                    Map.of(),
                    Map.of());
        }

        /**
         * The same node on {@code host}. Nodes on one host are processes on one machine: each has its own classes and
         * memory, and they share its disk, and its power.
         */
        public Node host(String host) {
            return new Node(name, java.util.Objects.requireNonNull(host), className, method, args, properties, env);
        }

        /** The same node with a system property, in each of its lives, over the cluster's ({@link Sandbox#property}). */
        public Node property(String key, String value) {
            return new Node(name, host, className, method, args, Settings.plus(properties, key, value), env);
        }

        /** The same node with an environment variable, in each of its lives, over the cluster's ({@link Sandbox#env}). */
        public Node env(String name, String value) {
            return new Node(this.name, host, className, method, args, properties, Settings.plus(env, name, value));
        }

        public String name() {
            return name;
        }

        public String host() {
            return host;
        }
    }

    private final Map<String, Node> nodes;

    private Cluster(Program program, Settings settings, Map<String, Node> nodes) {
        super(program, settings);
        this.nodes = nodes;
    }

    @Override
    Cluster copy(Program program, Settings settings) {
        return new Cluster(program, settings, nodes);
    }

    /** A cluster of programs from the class path {@code anchor} is on. */
    public static Cluster of(Class<?> anchor) {
        return new Cluster(
                        Program.shared(
                                anchor.getClassLoader(), nz.rd.determino.internal.sandbox.Rewriting.NONE, new Object()),
                        Settings.defaults(),
                        Map.of())
                .fromBuild();
    }

    /** A cluster of programs from {@code loader}'s class path (as {@link Scenario#of(ClassLoader, String, String, Object...)}). */
    public static Cluster of(ClassLoader loader) {
        return new Cluster(
                        Program.shared(loader, nz.rd.determino.internal.sandbox.Rewriting.NONE, new Object()),
                        Settings.defaults(),
                        Map.of())
                .fromBuild();
    }

    /**
     * The same cluster with this node (in place of one of the same name). Fails at once, as {@link Scenario#of} does,
     * if the cluster's class path has no such class, or the class has no such method or more than one with that many
     * parameters.
     */
    public Cluster node(Node node) {
        Class<?> c;
        try {
            c = Class.forName(node.className, false, program.source);
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("node " + node.name + ": no class " + node.className, e);
        }
        Scenario.entryPoint(c, node.method, node.args.length);
        Map<String, Node> m = new LinkedHashMap<>(nodes);
        m.put(node.name, node);
        return new Cluster(program, settings, java.util.Collections.unmodifiableMap(m));
    }

    /**
     * The same cluster with a node on a host of its own: {@code node(Node.of(name, className, method, args))}. For a
     * shared host, or a node's own properties, give a {@link Node}.
     */
    public Cluster node(String name, String className, String method, Object... args) {
        return node(Node.of(name, className, method, args));
    }

    /**
     * The same cluster on a network that partitions: at each write from one node to another, with this probability
     * under a random oracle, the link between them is cut for one of these durations (the first the usual; to the
     * millisecond), each a choice. Nothing crosses it until it heals, so timeouts on either side fire as they would.
     * Only between nodes: a scenario's one program has no links to cut.
     */
    public Cluster networkPartitions(double probability, java.time.Duration... durations) {
        long[] millis = new long[durations.length];
        for (int i = 0; i < durations.length; i++) {
            millis[i] = millis(durations[i], "partition");
        }
        return withMachine(o -> o.partitioning(probability, millis));
    }

    /**
     * One run: the harness on the run's first thread, the nodes as it starts them, {@code oracle} choosing. A run that
     * stalls at the step limit is recovered unless {@link #strictStalls} (see there).
     */
    public Outcome run(Oracle oracle, Harness harness) {
        Outcome o = recovered(
                Engine.run(body(harness), config(oracle)), s -> with(program, s).body(harness));
        return program.verifyReuse(o, () -> replay(o.schedule(), harness)); // Classes reused: checked now and then.
    }

    /**
     * The run {@code schedule} describes, with the same harness: strictly, as {@link Scenario#replay} makes it, under the
     * edition and the spins it was recorded with.
     */
    public Outcome replay(nz.rd.determino.run.Schedule schedule, Harness harness) {
        Cluster under = replayedUnder(schedule);
        Outcome o = Engine.run(under.body(harness), under.config(Oracle.replay(schedule, false)));
        return strict(schedule, schedule.assumed().isEmpty() ? o : o.assuming(schedule.assumed()), under.describe());
    }

    /** {@code failing} cut down to the departures the failure needs, with the same harness: as {@link Scenario#shrink(nz.rd.determino.run.Schedule, java.util.function.Predicate, int, java.time.Duration)}. */
    public Outcome shrink(
            nz.rd.determino.run.Schedule failing,
            java.util.function.Predicate<Outcome> fails,
            int maxRuns,
            java.time.Duration maxTime,
            Harness harness) {
        Cluster under = replayedUnder(failing);
        return nz.rd.determino.internal.engine.Shrinker.shrink(
                under.body(harness), failing, fails, c -> under.config(c.oracle()), maxRuns, maxTime)
                .outcome();
    }

    /** As {@link #run(Oracle, Harness)}, with everything else about the run chosen too, over the cluster's own: for tests. */
    Outcome run(Config config, Harness harness) {
        return Engine.run(body(harness), configure(config));
    }

    /** Every run within {@code bound} departures of the usual one (see {@link Scenario#explore(int)}). */
    public SearchResult explore(int bound, Harness harness) {
        return search(harness).bound(bound).run();
    }

    /** Every run within {@code bound} departures of the usual one (see {@link Scenario#explore(int, Reduction)}). */
    public SearchResult explore(int bound, Reduction reduction, Harness harness) {
        return search(harness).bound(bound).reduction(reduction).run();
    }

    /** A search to shape before it runs, as {@link Scenario#search}: a limit on its runs or its time, threads, progress. */
    public Search search(Harness harness) {
        return Explorer.of(body(harness))
                .configure(this::configure)
                .check((made, again) -> program.verifyReuse(made, () -> again.apply(body(harness))))
                .recovery(
                        settings.on(Option.STRICT_STALLS)
                                ? null
                                : stalled ->
                                        recover(stalled, s -> with(program, s).body(harness), false))
                .search();
    }

    private Body body(Harness harness) {
        check();
        boolean fresh = Program.checking(); // A check of a run on reused classes (Program.verifyReuse).
        return main -> {
            Map<String, Map<String, String>> properties = new java.util.HashMap<>();
            Map<String, Map<String, String>> env = new java.util.HashMap<>();
            java.util.Set<String> hosts = new java.util.TreeSet<>();
            for (Node node : nodes.values()) {
                Map<String, String> p = new java.util.TreeMap<>(settings.properties);
                p.putAll(node.properties);
                properties.put(node.name, p);
                Map<String, String> e = new java.util.TreeMap<>(settings.env);
                e.putAll(node.env);
                env.put(node.name, e);
                hosts.add(node.host);
            }
            Machine machine = machine(main, properties, env, fresh);
            hosts.forEach(host -> provideFiles(machine, host));
            machine.world.nodes.enter(main, machine.world.nodes.boot("harness", "harness"));
            startSnapshots(main, machine);
            harness.run(new Control(main, machine));
        };
    }

    /** What the harness can do to the nodes. Each call is a step of the run, recorded and replayed like any other. */
    public final class Control {
        private final Ctx ctx;
        private final Machine machine;

        Control(Ctx ctx, Machine machine) {
            this.ctx = ctx;
            this.machine = machine;
        }

        /**
         * Starts a node, or starts it again after it died or ran to its end: fresh classes over its host's disk. One
         * still running is refused.
         */
        public void start(String name) {
            Node spec = nodes.get(name);
            if (spec == null) {
                throw new IllegalArgumentException("no node called " + name);
            }
            ctx.step(Op.change("start " + name, Op.ANYTHING));
            if (machine.world.nodes.running(ctx, name)) {
                throw new IllegalStateException(
                        name + " is running: kill it, or power its host off, to start it again");
            }
            Nodes.Node node = machine.world.nodes.boot(name, spec.host);
            Ctx first = ctx.spawn(
                    name,
                    c -> Nodes.invokeStatic(c, node.loader, spec.className, spec.method, Bridge.copyAll(spec.args)),
                    true);
            machine.world.nodes.enter(first, node);
        }

        /** {@code kill -9}: the node's memory goes; its host, and what it had written, unsynced or not, stay. */
        public void kill(String name) {
            machine.world.nodes.kill(ctx, name);
        }

        /** The host loses power: every node on it dies, and unsynced writes may be lost. */
        public void powerOff(String host) {
            machine.world.nodes.powerOff(ctx, host);
        }

        /**
         * Cuts the network link between hosts {@code a} and {@code b} until {@link #heal}: nothing crosses it, so
         * timeouts on either side fire as they would.
         */
        public void cut(String a, String b) {
            machine.world.links.cut(ctx, a, b, true);
        }

        /** Restores the link between hosts {@code a} and {@code b} that {@link #cut} cut. */
        public void heal(String a, String b) {
            machine.world.links.cut(ctx, a, b, false);
        }

        /** Sends a message to node {@code to}, which reads it with {@code Guest.receive}. */
        public void send(String to, String message) {
            machine.world.links.send(ctx, to, message);
        }

        /** The next message to the harness, waiting for ever for it. */
        public String receive() {
            return machine.world.links.receive(ctx, 0);
        }

        /** The next message to the harness, or null if none comes within {@code timeout} (to the millisecond). */
        public String receive(java.time.Duration timeout) {
            return machine.world.links.receive(ctx, positiveMillis(timeout));
        }

        /** Waits for {@code duration} of virtual time (to the millisecond). */
        public void sleep(java.time.Duration duration) {
            try {
                machine.threads.sleep(ctx, millis(duration, "sleep"));
            } catch (InterruptedException e) {
                throw new IllegalStateException("the harness was interrupted", e); // Nothing interrupts the harness.
            }
        }

        /**
         * The world's choice, made by the oracle: which of {@code options} happens (option 0 the usual), to explore
         * as any other outcome. A random oracle departs with probability 0.3.
         */
        public int choose(String what, String... options) {
            return ctx.choose(what, java.util.List.of(options), 0.3);
        }

        /** As {@link #choose(String, String...)}, with a random oracle taking each option as often as its weight says. */
        public int choose(String what, java.util.List<String> options, java.util.List<Double> weights) {
            return ctx.chooseWeighted(what, options, weights);
        }

        public void emit(String text) {
            ctx.step(Op.change("print", "stdout"));
            ctx.emit(text);
        }

        /** Another thread of the harness. */
        public void also(String name, Harness more) {
            Ctx t = ctx.spawn(name, c -> more.run(new Control(c, machine)));
            machine.world.nodes.enter(t, machine.world.nodes.node(ctx));
        }

        /**
         * Calls a static method in a node, on a thread of that node, and waits for it: plain data in, plain data
         * out. It is the node's own code running, so it is part of the run like anything else the node does.
         */
        public Object call(String name, String className, String method, Object... args) {
            Nodes.Node node = machine.world.nodes.nodeNamed(name);
            Object[] result = new Object[1];
            Object[] copied = Bridge.copyAll(args);
            Ctx t = ctx.spawn(
                    name + " (call)",
                    c -> result[0] = Bridge.copy(Nodes.invokeStatic(c, node.loader, className, method, copied)),
                    true);
            machine.world.nodes.enter(t, node);
            ctx.await(Op.use("join", "thread " + t.id()), () -> ctx.ended(t), Engine.NEVER);
            return result[0];
        }

        /**
         * Looks at a static field of a node's class: plain data as a copy, anything else as a {@link Handle}.
         * No code of the node runs and no step is taken, so looking can't change the run, and since one thread
         * runs at a time it sees a moment, not a blur. It reads what memory holds, outside any memory model.
         */
        public Object peek(String name, String className, String field) {
            Nodes.Node node = machine.world.nodes.nodeNamed(name);
            Class<?> c = node.loader.loaded(className);
            if (!node.alive || c == null || !node.isInitialised(c)) {
                machine.lookedInVain();
                throw new IllegalStateException(
                        className + " isn't initialised in " + name + " (looking mustn't be what initialises it)");
            }
            return new Handle(machine, node, c).get(field);
        }

        /**
         * Waits until {@code condition} holds: something about the nodes, found by looking ({@link #peek}, a
         * {@link Handle}). No code of any node runs, and the node needn't cooperate. It is a guard the engine
         * evaluates, and the wait is a step that uses just the fields and elements the condition read, so to a
         * search only a write to one of those races with it. A condition that throws (the node isn't up yet, a
         * field is still null) doesn't hold yet. If it never holds the run is a deadlock that says so.
         */
        public void waitUntil(String what, java.util.function.BooleanSupplier condition) {
            machine.waitUntil(ctx, "wait until " + what, condition, 0);
        }

        /** As {@link #waitUntil(String, java.util.function.BooleanSupplier)}; false if {@code timeout} passed first. */
        public boolean waitUntil(
                String what, java.util.function.BooleanSupplier condition, java.time.Duration timeout) {
            return machine.waitUntil(ctx, "wait until " + what, condition, positiveMillis(timeout));
        }

        private static long positiveMillis(java.time.Duration timeout) {
            long millis = millis(timeout, "timeout");
            if (millis == 0) {
                throw new IllegalArgumentException("a timeout of 0: must be positive (no timeout: leave it out)");
            }
            return millis;
        }
    }

    /**
     * A reference to an object of a node, for looking only: its fields and elements, by name. Dead once the node
     * has crashed: the object went with it.
     */
    public static final class Handle {
        private final Machine machine;
        private final Nodes.Node node;
        private final Object target;

        Handle(Machine machine, Nodes.Node node, Object target) {
            this.machine = machine;
            this.node = node;
            this.target = target;
        }

        private Object wrap(Object v) {
            if (v instanceof byte[] b) {
                return b.clone();
            }
            return Bridge.isPlain(v) ? v : new Handle(machine, node, v);
        }

        private void check() {
            if (!node.alive) {
                machine.lookedInVain();
                throw new IllegalStateException("node " + node.name + " has crashed: what this referred to is gone");
            }
        }

        /** A field of the object (or, for a handle on a class, a static field). */
        public Object get(String field) {
            check();
            for (Class<?> c = target instanceof Class<?> k ? k : target.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(field);
                    f.setAccessible(true);
                    machine.looked(target, c, field);
                    return wrap(f.get(target instanceof Class<?> ? null : target));
                } catch (NoSuchFieldException e) {
                    // look in the superclass
                } catch (ReflectiveOperationException | RuntimeException e) {
                    throw new IllegalStateException("can't read " + field + " of " + c.getName(), e);
                }
            }
            throw new IllegalArgumentException("no field " + field);
        }

        public int length() {
            check();
            return java.lang.reflect.Array.getLength(target);
        }

        public Object element(int i) {
            check();
            machine.lookedAt(target, i);
            return wrap(java.lang.reflect.Array.get(target, i));
        }

        public String className() {
            return (target instanceof Class<?> k ? k : target.getClass()).getName();
        }
    }
}
