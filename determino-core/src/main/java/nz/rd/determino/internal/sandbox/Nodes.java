package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import javax.management.MBeanServer;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * The run's nodes: each a process with its own classes (so its own statics), on a host whose disk it shares with
 * the other nodes there. This part boots a node's lives, knows which node each thread is on, and ends a node the
 * ways a process ends: killed, crashed with its host, powered off, or exiting, with its shutdown hooks.
 */
public final class Nodes {
    private final Machine machine;

    Nodes(Machine machine) {
        this.machine = machine;
    }

    /** The nodes now, by name: each one's latest life. */
    final Map<String, Node> byName = new HashMap<>();

    private boolean ofACluster;
    /** The node each thread is on, by the thread's id. */
    private final Map<String, Node> nodeOfThread = new HashMap<>();
    /** How many lives each node has begun. */
    private final Map<String, Integer> incarnations = new HashMap<>();
    /** How many processes the run has started, for their ids ({@link Node#pid}). */
    private int pids;

    /**
     * One life of a node: a process. What dying discards: its classes (so its statics), objects and threads. The
     * disk belongs to its host, which several nodes may share and which outlives them.
     */
    public static final class Node {
        public final String name;
        final String host;
        final int incarnation;
        /** The process's id as the run gives it ({@code RuntimeMXBean.getPid}), by the order the run started its nodes in. */
        long pid;
        /** Virtual nanoseconds when this process began, for its up time: 0 for the run's own. */
        long startedNanos;

        public final Program.Loader loader;
        public boolean alive = true;
        /** How many garbage collections it has made. */
        int collections;

        final List<Ctx> threads = new ArrayList<>();
        final ArrayDeque<String> inbox = new ArrayDeque<>();
        /**
         * {@code System.getProperties()}: the node's own copy of {@link #initialProperties}, made when something may
         * change it or keep it ({@link #properties()}). Most runs only read a few, if that.
         */
        private Properties properties;
        /** From {@link #baseProperties} and what it was configured with: only read, as other runs share it. */
        Properties initialProperties;
        /** {@code System.getenv()}: what it was configured with, and nothing else. */
        Map<String, String> env = Map.of();
        /** Classes whose static initialiser has finished: looking at their statics runs no guest code. */
        Set<String> initialised = new HashSet<>();

        /** Whether looking at {@code c}'s statics runs no guest code: its initialiser has finished, or it has none. */
        public boolean isInitialised(Class<?> c) {
            return initialised.contains(c.getName()) || !ClassInit.hasInitialiser(c);
        }

        /** Its loader's classes this run has used ({@link ClassInit#used}), in the order it first did. */
        List<Class<?>> used = new ArrayList<>();
        /** Whose disk its files are on: its host's, or (a host of {@code Guest.setHost}) its process's. */
        String diskHost;
        /** For a host of {@code Guest.setHost}: the process it is part of, whose memory it shares. */
        Node process;
        /** Its thread groups, made when first asked for. */
        Threads.Groups groups;
        /** The names its lookups failed for, and when (virtual nanoseconds): the JDK's negative cache ({@link SocketsRt#unknownHost}). */
        final Map<String, Long> unresolved = new HashMap<>();

        /** The node whose JVM it runs in: itself, but for a host of {@code Guest.setHost}. */
        Node jvm() {
            return process != null ? process : this;
        }

        /** Its live system properties, to change or to hand out. */
        Properties properties() {
            if (process != null) {
                return process.properties();
            }
            if (properties == null) {
                properties = (Properties) initialProperties.clone();
            }
            return properties;
        }

        /** {@code System.setProperties}: null for the ones it started with. */
        void setProperties(Properties props) {
            if (process != null) {
                process.setProperties(props);
            } else {
                properties = props != null ? props : (Properties) initialProperties.clone();
            }
        }

        /** Its system properties, to read one now. */
        Properties propertiesNow() {
            Node n = process != null ? process : this;
            return n.properties != null ? n.properties : n.initialProperties;
        }
        /** How its {@code java.util.logging} starts, from its first use on. */
        LoggingStart logging;
        /** Its platform MBean server, made when first asked for. */
        MBeanServer mbeans;
        /** What it set of the JVM's own statics ({@link JvmGlobals}), made when first asked for. */
        JvmGlobals globals;
        /** Its shutdown hooks, in the order registered; and whether they have been started. */
        final List<Thread> hooks = new ArrayList<>();
        /** The files that {@code File.deleteOnExit} named, in that order; and whether they have been deleted. */
        final Set<String> deleteOnExit = new LinkedHashSet<>();

        boolean deletedOnExit;

        boolean shuttingDown;
        boolean halting;

        /** Whether it has something to run as it ends: hooks, or files to delete. */
        boolean hasEndings() {
            return !hooks.isEmpty() || !deleteOnExit.isEmpty();
        }

        /**
         * Its main method has returned with no hook to run: the last thread that isn't a daemon to end runs the
         * hooks.
         */
        boolean mainReturned;
        /** Its threads that aren't daemons and have nothing left to do but end ({@link Nodes#threadEnds}). */
        final Set<Ctx> leaving = new HashSet<>();

        Node(String name, String host, int incarnation, Program.Loader loader) {
            this.name = name;
            this.host = host;
            this.incarnation = incarnation;
            this.loader = loader;
            this.diskHost = host;
        }
    }

    /**
     * {@code Guest.setHost}: the calling thread, and the threads it starts from now on, are on {@code host}, a node
     * of the network that shares its process's memory and disk. A host that crashed comes back as a new one.
     */
    void setHost(Ctx ctx, String host) {
        Node from = node(ctx);
        Node base = from.process != null ? from.process : from;
        if (host.equals(from.host)) {
            return;
        }
        Node n = host.equals(base.host) ? base : null;
        if (n == null) {
            Node old = byName.get(host);
            if (old != null && old.alive && old.process == base) {
                n = old;
            } else {
                n = new Node(host, host, incarnations.merge(host, 1, Integer::sum), base.loader);
                n.pid = base.pid; // The same process, seen as a node of its own.
                n.process = base;
                n.diskHost = base.diskHost;
                n.initialised = base.initialised;
                n.used = base.used;
                n.initialProperties = base.initialProperties;
                n.env = base.env;
                byName.put(host, n);
            }
        }
        from.threads.remove(ctx);
        enter(ctx, n);
    }

    /**
     * {@code Guest.kill}, {@code Guest.powerOff}: every thread on {@code host} stops; its sockets close; its monitors
     * are free; each file under {@code dataDir} (if not null) not synced keeps its synced contents or what it held,
     * as the oracle says. The caller, if it is on that host, stops last. How many threads were stopped.
     */
    int crashHost(Ctx ctx, String host, String dataDir) {
        machine.step(ctx, Op.change("crash " + host, Op.ANYTHING));
        int killed = 0;
        boolean self = false;
        Node mine = node(ctx);
        String disk = mine.diskHost;
        for (Node n : List.copyOf(byName.values())) {
            if (!n.host.equals(host) || !n.alive || n.name.equals("harness")) {
                continue;
            }
            for (Ctx t : n.threads) {
                if (!ctx.ended(t)) {
                    killed++;
                }
            }
            machine.monitors.released(n.threads);
            machine.world.net.reset(n);
            if (n == mine) {
                self = true;
                n.alive = false;
                machine.world.disks.died(n);
                continue;
            }
            die(ctx, n, false);
            disk = n.diskHost;
        }
        if (dataDir != null) {
            machine.world.disks.crashUnder(ctx, disk, host, Disks.norm(dataDir));
        }
        if (self) {
            for (Ctx t : mine.threads) {
                if (t != ctx) {
                    machine.engine().kill(t);
                }
            }
            machine.engine().kill(ctx);
        }
        return killed;
    }

    /** The node of that name now, or null. */
    Node nodeOrNull(String name) {
        return byName.get(name);
    }

    /**
     * The host JVM's version and vendor properties, the part of {@link #baseProperties} taken from the host: read once,
     * as every run asked for the same (a scan of every host property, a noticeable share of a short run).
     */
    private static final Map<String, String> HOST_PROPERTIES = hostProperties();

    private static Map<String, String> hostProperties() {
        Map<String, String> m = new java.util.TreeMap<>();
        for (String key : System.getProperties().stringPropertyNames()) {
            if (key.startsWith("java.version")
                    || key.startsWith("java.specification.")
                    || key.startsWith("java.vm.")
                    || key.startsWith("java.runtime.")
                    || key.startsWith("java.vendor")
                    || key.equals("java.class.version")
                    || key.equals("sun.arch.data.model")) {
                m.put(key, System.getProperty(key));
            }
        }
        return java.util.Collections.unmodifiableMap(m);
    }

    /**
     * {@link #baseProperties} for each set of given properties seen: a node's initial properties are only read (its
     * live ones are a copy), and building them (a {@code Properties} grown key by key) was a tenth of a short run.
     * At most {@value #MAX_INITIAL} sets kept.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Map<String, String>, Properties> INITIAL =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static final int MAX_INITIAL = 256;

    static Properties initialProperties(Map<String, String> given) {
        Properties p = INITIAL.get(given);
        if (p == null) {
            if (INITIAL.size() >= MAX_INITIAL) {
                INITIAL.clear();
            }
            Map<String, String> key = new HashMap<>(given);
            p = INITIAL.computeIfAbsent(key, Nodes::baseProperties);
        }
        return p;
    }

    /**
     * What every node's {@code System.getProperties()} starts as: the host JVM's version and encodings, and the rest
     * fixed (a Linux machine, user {@code guest} in {@code /home/guest}), so nothing of the real host shows.
     */
    static Properties baseProperties(Map<String, String> set) {
        Properties p = new Properties();
        HOST_PROPERTIES.forEach(p::setProperty);
        // A machine in UTF-8 (JvmGlobals: Charset.defaultCharset()), in UTC and en-US unless the scenario says
        // otherwise.
        for (String key : new String[] {
            "file.encoding", "native.encoding", "sun.jnu.encoding", "stdout.encoding", "stderr.encoding"
        }) {
            p.setProperty(key, "UTF-8");
        }
        p.setProperty("user.timezone", "UTC");
        p.setProperty("user.language", "en");
        p.setProperty("user.country", "US");
        p.setProperty("os.name", "Linux");
        p.setProperty("os.arch", "amd64");
        p.setProperty("sun.cpu.endian", "little"); // As amd64 is; Sandbox.platform says otherwise.
        p.setProperty("os.version", "6.0");
        p.setProperty("file.separator", "/");
        p.setProperty("path.separator", ":");
        p.setProperty("line.separator", "\n");
        p.setProperty("user.name", "guest");
        p.setProperty("user.home", "/home/guest");
        p.setProperty("user.dir", "/home/guest");
        p.setProperty("java.io.tmpdir", "/tmp");
        p.setProperty("java.home", "/opt/java");
        p.setProperty("java.class.path", "");
        p.setProperty("java.library.path", "");
        if (set != null) {
            p.putAll(set);
        }
        return p;
    }

    /** Every loader the run's nodes have had, for the run to give back when it is over ({@link #giveBack}). */
    private final List<Program.Loader> loaders = new ArrayList<>();

    /** Null if this run may use classes an earlier run gave back ({@link Program#takeLoader}); else why not. */
    private String whyNotReuse() {
        return machine.program.reuseClasses && !fresh ? null : Program.OFF;
    }

    /** Whether the run checks one on reused classes ({@link Program#verifyReuse}): new loaders, kept by no one. */
    boolean fresh;

    /** The run is over: each of its loaders is given back for another run if {@code clean} ({@link Program#giveBack}). */
    void giveBack(boolean clean) {
        boolean reused = false;
        for (Program.Loader l : loaders) {
            reused |= l.reused;
            machine.program.giveBack(l, clean);
        }
        loaders.clear();
        Program.ranOnReused(reused); // For a check of the run (Program.verifyReuse), on the thread that ran it.
    }

    /** A node's next life, on {@code host}: fresh classes. */
    public Node boot(String name, String host) {
        // What the JVM-run initialisers of its classes may capture: a loader given back goes only to a node like it.
        MachineConfig.JvmConfig jvm = machine.config.jvm();
        Object key = java.util.Arrays.asList(
                jvm.processors(),
                jvm.carriers(),
                jvm.timeZone(),
                jvm.locale(),
                jvm.platform(),
                machine.config.world().nodeProperties().get(name),
                machine.config.world().nodeEnv().get(name));
        Program.Loader loader = machine.program.takeLoader(whyNotReuse(), key);
        loaders.add(loader);
        loader.machine = machine;
        Node n = new Node(name, host, incarnations.merge(name, 1, Integer::sum), loader);
        n.pid = 1024 + pids++;
        // Now on the run's clock: the last read of it may be long before (a harness that slept, then started this).
        n.startedNanos = machine.engine().now();
        Map<String, String> given = new HashMap<>();
        Locale locale = machine.config.jvm().locale();
        given.put("user.timezone", machine.config.jvm().timeZone().getId());
        given.put("user.language", locale.getLanguage());
        given.put("user.country", locale.getCountry());
        if (!locale.getScript().isEmpty()) {
            given.put("user.script", locale.getScript());
        }
        if (!locale.getVariant().isEmpty()) {
            given.put("user.variant", locale.getVariant());
        }
        nz.rd.determino.Platform platform = machine.config.jvm().platform();
        if (platform != null) {
            given.putAll(platform.properties());
        }
        Map<String, String> configured = machine.config.world().nodeProperties().get(name);
        if (configured != null) {
            given.putAll(configured);
        }
        n.initialProperties = initialProperties(given);
        n.env = Map.copyOf(machine.config.world().nodeEnv().getOrDefault(name, Map.of()));
        ofACluster |= byName.isEmpty() && name.equals("harness");
        byName.put(name, n);
        return n;
    }

    public void enter(Ctx thread, Node node) {
        nodeOfThread.put(thread.id(), node);
        node.threads.add(thread);
    }

    public Node node(Ctx thread) {
        return nodeOfThread.get(thread.id());
    }

    public Node nodeNamed(String name) {
        Node n = byName.get(name);
        if (n == null) {
            throw new IllegalArgumentException("no node called " + name);
        }
        return n;
    }

    /**
     * Whether the node of that name is up: a thread of it that isn't a daemon hasn't ended, its main thread or another,
     * as a JVM goes on when main returns. One that ran to its end may start again: what its process had left (daemon
     * threads, connections) goes now, as it does when a JVM ends.
     */
    public boolean running(Ctx ctx, String name) {
        Node n = byName.get(name);
        if (n == null || !n.alive || n.threads.isEmpty()) {
            return false;
        }
        if (!ctx.ended(n.threads.get(0)) || machine.threads.anyOtherUserThread(ctx, t -> process(t) == n)) {
            return true;
        }
        die(ctx, n, false);
        return false;
    }

    /**
     * The methods {@link #invokeStatic} has found, by class, then name and parameter count: a class's runs share its
     * {@code Class} when the program's classes are reused, and {@code getDeclaredMethods} copies every method of it
     * (a litmus class has hundreds) on each call.
     */
    private static final ClassValue<java.util.concurrent.ConcurrentHashMap<String, Method>> ENTRY_METHODS =
            new ClassValue<>() {
                @Override
                protected java.util.concurrent.ConcurrentHashMap<String, Method> computeValue(Class<?> type) {
                    return new java.util.concurrent.ConcurrentHashMap<>();
                }
            };

    /** The one method {@code method} of {@code c} (or inherited) with {@code arity} parameters. */
    private static Method entryMethod(Class<?> c, String className, String method, int arity)
            throws NoSuchMethodException {
        Method m = null;
        for (Class<?> k = c; k != null && m == null; k = k.getSuperclass()) { // The class's own, else an inherited one.
            for (Method candidate : k.getDeclaredMethods()) {
                if (candidate.getName().equals(method)
                        && candidate.getParameterCount() == arity
                        && !candidate.isBridge()) {
                    if (m != null) {
                        // getDeclaredMethods' order isn't the same on every host: picking one would be the host's
                        // choice.
                        throw new IllegalArgumentException(k.getName() + " has more than one method " + method
                                + " with " + arity + " parameter(s): " + m + " and " + candidate
                                + "; a node's method must be the only one");
                    }
                    m = candidate;
                }
            }
        }
        if (m == null) {
            throw new NoSuchMethodException(className + "." + method + " with " + arity + " parameter(s)");
        }
        return m;
    }

    /**
     * Calls a static method of a node's class on the calling thread; its result, if it returned one. An instance
     * method (a JUnit test's) is called on a new instance, made inside the run with its no-argument constructor.
     */
    public static Object invokeStatic(Ctx ctx, ClassLoader loader, String className, String method, Object[] args)
            throws Exception {
        Thread.currentThread()
                .setContextClassLoader(loader); // Libraries load their plugins through it (metrics reporters, say).
        Threads.inherit(
                null); // A program's first thread inherits nothing (not the host thread's that made its carrier).
        Machine machine = Machine.of(ctx);
        Class<?> c = Class.forName(className, true, loader);
        Method m = ENTRY_METHODS.get(c).get(method + "/" + args.length);
        if (m == null) {
            m = entryMethod(c, className, method, args.length);
            m.setAccessible(true);
            ENTRY_METHODS.get(c).put(method + "/" + args.length, m);
        }
        machine.threads.carried(ctx);
        try {
            Object receiver = null;
            if (!Modifier.isStatic(m.getModifiers())) {
                Constructor<?> k = c.getDeclaredConstructor();
                k.setAccessible(true);
                receiver = k.newInstance();
            }
            Object result = m.invoke(receiver, args);
            machine.output.endLine(ctx);
            Node n = machine.world.nodes.node(ctx);
            if (ctx.id().equals("t") && !method.equals("main")) {
                machine.testReturned();
            }
            if (n != null && !n.name.equals("harness") && !n.threads.isEmpty() && n.threads.get(0) == ctx) {
                machine.world.nodes.naturalEnd(
                        ctx); // A process's main thread: the shutdown hooks, once the others are done.
            }
            if (result != null && ctx.id().equals("t")) {
                // No step of its own, as nothing follows it here; but it is output, ordered with what others print.
                machine.engine().unseen(Op.change("print", "stdout"));
                ctx.emit(String.valueOf(result));
            }
            return result;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            Machine.of(ctx).nulls().explain(cause);
            Machine.of(ctx).output.endLine(ctx);
            if (cause instanceof Exception x) {
                throw x;
            }
            throw (Error) cause;
        } finally {
            machine.threads.left(ctx);
        }
    }

    // ---- dying ----

    /**
     * A process dies ({@code kill -9}): every thread stops where it stands, its memory (its classes, so its
     * statics, and every object) is gone, and what was in flight to it reaches nobody. Its host lives on, and
     * with it the operating system's cache: what the process had written reaches the disk whether it had synced
     * it or not, and another process on the host goes on reading it.
     */
    public void kill(Ctx ctx, String name) {
        Node n = nodeNamed(name);
        machine.step(ctx, Op.change("kill " + name, Op.ANYTHING));
        die(ctx, n, false);
    }

    /**
     * Its threads stop where they stand; the calling thread, if it is one of them, last (it doesn't return).
     *
     * @param power whether the host lost power (its connections go silent) rather than the process dying (they close)
     */
    private void die(Ctx ctx, Node n, boolean power) {
        n.alive = false;
        machine.world.net.died(n, power);
        machine.world.disks.died(n);
        boolean self = false;
        for (Ctx t : n.threads) {
            machine.tso.discard(t);
            machine.virtualThreads.dismount(t);
            if (t == ctx) {
                self = true;
            } else {
                machine.engine().kill(t);
            }
        }
        n.inbox.clear();
        if (self) {
            machine.engine().kill(ctx);
        }
    }

    // ---- shutdown hooks: the process's own (Runtime's, never the host JVM's) ----

    private Node process(Ctx ctx) {
        Node n = node(ctx);
        return n.process != null ? n.process : n;
    }

    private String hooksName(Node n) {
        return "shutdown hooks of " + n.name;
    }

    void addShutdownHook(Ctx ctx, Thread hook) {
        Node n = process(ctx);
        if (hook == null) {
            throw new NullPointerException();
        }
        machine.step(ctx, Op.change("add a shutdown hook", hooksName(n)));
        if (n.shuttingDown) {
            throw new IllegalStateException("Shutdown in progress");
        }
        if (machine.threads.startedAs(hook) != null) {
            throw new IllegalArgumentException("Hook already running");
        }
        if (at(n.hooks, hook) >= 0) {
            throw new IllegalArgumentException("Hook previously registered");
        }
        machine.release(ctx, n.hooks); // ApplicationShutdownHooks' lock: what came before, the hook sees.
        n.hooks.add(hook);
    }

    /** Where {@code hook} is, by identity, as the JDK keeps them: a program's Thread may have an {@code equals}. */
    private static int at(List<Thread> hooks, Thread hook) {
        for (int i = 0; i < hooks.size(); i++) {
            if (hooks.get(i) == hook) {
                return i;
            }
        }
        return -1;
    }

    boolean removeShutdownHook(Ctx ctx, Thread hook) {
        Node n = process(ctx);
        if (hook == null) {
            throw new NullPointerException();
        }
        machine.step(ctx, Op.change("remove a shutdown hook", hooksName(n)));
        if (n.shuttingDown) {
            throw new IllegalStateException("Shutdown in progress");
        }
        int at = at(n.hooks, hook);
        if (at < 0) {
            return false;
        }
        n.hooks.remove(at);
        if (n.logging != null) {
            n.logging.hookRemoved(at);
        }
        return true;
    }

    /** {@code File.deleteOnExit}: the file goes once the hooks have run, one of which may still name another. */
    void deleteOnExit(Ctx ctx, String path) {
        Node n = process(ctx);
        machine.step(ctx, Op.change("delete on exit " + path, hooksName(n)));
        if (n.deletedOnExit) {
            throw new IllegalStateException("Shutdown in progress");
        }
        n.deleteOnExit.add(path);
    }

    /** Deletes the files that the process named, the last first, as the JVM does: a directory after what is in it. */
    private void deleteOnExit(Ctx ctx, Node n) {
        n.deletedOnExit = true;
        List<String> paths = new ArrayList<>(n.deleteOnExit);
        Collections.reverse(paths);
        for (String path : paths) {
            try {
                machine.world.disks.delete(ctx, path);
            } catch (IOException e) {
                // A directory that isn't empty: it stays.
            }
        }
    }

    /** Whether the process has hooks to run, logging's among them if it has yet to start ({@link LoggingStart}). */
    private boolean hasHooks(Ctx ctx, Node n) {
        if (n.logging != null && machine.config.jvm().shutdownHooks()) {
            n.logging.beforeHooks(ctx, machine.threads.anyOtherThread(ctx, t -> process(t) == n));
        }
        return n.hasEndings();
    }

    /** Starts the process's hooks, all at once as the JVM does, and waits for them to end. */
    private void runHooks(Ctx ctx, Node n) {
        hasHooks(ctx, n);
        n.shuttingDown = true;
        if (!n.hasEndings() || !machine.config.jvm().shutdownHooks()) {
            return;
        }
        if (n.hooks.isEmpty()) {
            deleteOnExit(ctx, n);
            return;
        }
        machine.acquire(ctx, n.hooks);
        List<Ctx> running = new ArrayList<>();
        for (Thread h : List.copyOf(n.hooks)) {
            machine.threads.threadStart(ctx, h);
            running.add(machine.threads.startedAs(h));
        }
        ctx.await(
                Op.use("wait for the shutdown hooks", hooksName(n)),
                () -> running.stream().allMatch(ctx::ended),
                Engine.NEVER);
        machine.compiler.loadBarrier(ctx);
        deleteOnExit(ctx, n);
    }

    /**
     * The program's natural end (its main method returned): when every other thread that isn't a daemon has ended,
     * the hooks run, as the JVM's {@code DestroyJavaVM} thread does. A test's run when the others have ended or only wait
     * for work: its runner exits then, and leaves a pool's idle workers no say.
     */
    void naturalEnd(Ctx ctx) {
        Node n = process(ctx);
        lookForHooks(ctx, n);
        if (n.shuttingDown || !machine.config.jvm().shutdownHooks() || !hasHooks(ctx, n)) {
            n.mainReturned = true;
            return; // A hook registered later runs when the last thread ends (threadEnds).
        }
        awaitsRunner = machine.hasTestReturned();
        awaitOthers(ctx, n);
        awaitsRunner = false;
        if (!n.shuttingDown) { // One of them may have called System.exit.
            runHooks(ctx, n);
        }
    }

    /**
     * A step before a thread that is about to end sees whether there are hooks to run, while another could still register
     * one: a search tries both orders.
     */
    private void lookForHooks(Ctx ctx, Node n) {
        if (!n.shuttingDown
                && machine.config.jvm().shutdownHooks()
                && machine.threads.anyOtherThread(ctx, t -> process(t) == n)) {
            Op look = Op.use("look for shutdown hooks", hooksName(n));
            Op leave = look.changing("the threads of " + n.name + " that are leaving");
            // Where there are hooks (logging may have one put off), the last thread to come here runs them: which that
            // is goes by the order. Asked anew each time, as one may be registered while this waits.
            ctx.await(() -> !n.hasEndings() && n.logging == null ? look : leave, () -> true, Engine.NEVER);
        }
    }

    /** Whether the main thread of a test that has returned waits to run its hooks. */
    private boolean awaitsRunner;

    boolean awaitsRunner() {
        return awaitsRunner;
    }

    /** Waits for the process's other threads that aren't daemons to end: only then does the JVM start its hooks. */
    private void awaitOthers(Ctx ctx, Node n) {
        Op wait = Op.use("wait for the program's threads", hooksName(n));
        ctx.await(
                () -> machine.threads.usingOtherUserThreads(ctx, t -> process(t) == n, wait),
                () -> machine.runnerExits() || !machine.threads.anyOtherUserThread(ctx, t -> process(t) == n),
                Engine.NEVER);
        machine.compiler.loadBarrier(ctx);
    }

    /**
     * A thread of the program ends: if it is the last that isn't a daemon, after main returned, the hooks run. The last to
     * come here, that is: another may have been here and not have ended yet, and it won't come again.
     */
    void threadEnds(Ctx ctx, Thread t) {
        Node n = process(ctx);
        if (t.isDaemon()) {
            return;
        }
        if (n.mainReturned) {
            lookForHooks(ctx, n);
        }
        n.leaving.add(ctx);
        if (!n.mainReturned || n.shuttingDown || !machine.config.jvm().shutdownHooks()) {
            return;
        }
        // Main has nothing left to do, though it may not have ended yet: it isn't one to look for.
        Ctx main = n.threads.get(0);
        if (!machine.threads.anyOtherUserThread(
                        ctx, other -> other != main && process(other) == n && !n.leaving.contains(other))
                && hasHooks(ctx, n)) {
            if (machine.threads.anyOtherUserThread(ctx, other -> process(other) == n)) {
                awaitOthers(ctx, n);
            }
            if (!n.shuttingDown) {
                runHooks(ctx, n);
            }
        }
    }

    /** {@code Runtime.halt}: the process ends at once, no hooks. */
    void halt(Ctx ctx, int status) {
        machine.drain(ctx);
        machine.step(ctx, Op.change("halt " + status, Op.ANYTHING));
        Node p = process(ctx);
        p.halting = true;
        p.shuttingDown = true;
        exit(ctx, status);
    }

    /**
     * {@code System.exit}, {@code Runtime.exit} and {@code halt}: the process runs its shutdown hooks (not for
     * {@code halt}) and ends. The program's only node ends the run, as {@code EXITED} with its status; a node of
     * several is a node that died.
     */
    void exit(Ctx ctx, int status) {
        Node n = node(ctx);
        machine.drain(ctx);
        Node p = process(ctx);
        if (!p.halting && machine.config.jvm().shutdownHooks()) {
            // The step first: whether the hooks run already is asked in it, as another thread may start them before it.
            machine.step(ctx, Op.change("exit " + status, Op.ANYTHING));
            if (p.shuttingDown && p.hasEndings()) {
                // An exit while the hooks run (from one of them, or anyone): blocks for ever, as the JVM's does.
                ctx.await(Op.change("exit " + status + " during shutdown", hooksName(p)), () -> false, Engine.NEVER);
            }
            if (!p.shuttingDown && hasHooks(ctx, p)) {
                Thread self = machine.threads.currentThread(ctx);
                if (self != null && self.isDaemon() && onlyProcess(n)) {
                    // The program's other threads may all end while the hooks run: the exit still ends it, with its
                    // status, where the last thread's end would have. It takes one that isn't a daemon to see that.
                    ctx.spawn(
                            "System.exit",
                            c -> c.await(Op.use("wait for the exit", hooksName(p)), () -> false, Engine.NEVER),
                            false);
                }
                runHooks(ctx, p);
            }
            p.shuttingDown = true;
        }
        if (!p.halting) { // Its step is taken.
            machine.step(ctx, Op.change("exit " + status, Op.ANYTHING));
        }
        machine.output.endLines(ctx);
        if (onlyProcess(n)) {
            machine.engine().exit(status);
        }
        die(ctx, n, false);
    }

    /** Whether the run is a cluster's, whose first node is its harness. */
    boolean ofACluster() {
        return ofACluster;
    }

    /** Whether the run is of this one process, and ends with it: not a cluster, which its harness ends. */
    private boolean onlyProcess(Node n) {
        return n.name.equals("main") && n.incarnation == 1 && byName.size() == 1;
    }

    /**
     * A host loses power: every node on it dies, and its disk keeps what was synced and, of each unsynced write,
     * as the oracle decides, the write or nothing.
     */
    public void powerOff(Ctx ctx, String host) {
        if (host.equals(node(ctx).host)) {
            throw new IllegalArgumentException("the harness can't cut its own host's power");
        }
        machine.step(ctx, Op.change("power off " + host, Op.ANYTHING));
        for (Node n : byName.values()) {
            if (n.host.equals(host) && n.alive) {
                die(ctx, n, true);
            }
        }
        machine.world.disks.powerOff(ctx, host);
    }
}
