package nz.rd.determino.jdi;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.LaunchingConnector;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.LocatableEvent;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.ClassPrepareRequest;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.MethodExitRequest;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Steers a real JVM through JDWP: no instrumentation, no simulation, the unmodified code on a plain JVM; the debugger
 * only stops threads at chosen places and lets them go again. Its use here: showing a determino finding on the real
 * JVM, forcing the interleaving or fault timing a scenario found (and telling a real bug from a determino artefact),
 * and doing that in seconds rather than a long simulated run.
 *
 * <p>A <em>probe</em> names a place: {@code "pkg.Cls:123"} (a source line), {@code "pkg.Cls#method"} (the method's
 * first line) or {@code "pkg.Cls#method:exit"} (each return from it; {@code ret} is the return value). Nested classes
 * use {@code $}. A probe can be narrowed to threads whose names match a regular expression, to hits that pass a
 * predicate (which reads the stopped thread's frame: {@link Hit#value}), and to the nth such hit. What it does then:
 * <ul>
 *   <li>{@link Probe#trace()}: records the hit (time, JVM, thread, place; {@link #trace()} returns them all);</li>
 *   <li>{@link Probe#then(Consumer)}: runs code in the debugger while the thread is stopped (e.g. cut the network);</li>
 *   <li>{@link Probe#hold()}: keeps the thread stopped and hands the hit to {@link #await}; it runs on when the
 *       caller {@link Hit#resume()}s it. Only that thread stops: the rest of the JVM runs on.</li>
 * </ul>
 * Probes may be added before or after the classes load. One driver may steer several JVMs (one per server of a
 * cluster): {@link #launch} starts one under the debugger, {@link #attach} joins one started with
 * {@code -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=HOST:PORT}.
 *
 * <pre>{@code
 * try (JdiDriver d = new JdiDriver()) {
 *     d.attach("zk3", "127.0.0.1", 5003, Duration.ofSeconds(20));
 *     Probe p = d.probe("org.apache.zookeeper.server.quorum.Leader#propose:exit")
 *             .when(h -> h.value("arg0.hdr.type").equals(16)).nth(2).hold();
 *     Hit h = d.await(p, Duration.ofMinutes(1));
 *     cutTheNetwork(h.vm());
 *     h.resume();
 * }
 * }</pre>
 */
public final class JdiDriver implements AutoCloseable {
    private final List<Target> targets = new CopyOnWriteArrayList<>();
    private final List<Probe> probes = new CopyOnWriteArrayList<>();
    private final List<String> trace = Collections.synchronizedList(new ArrayList<>());
    private final long t0 = System.nanoTime();
    private volatile PrintStream out = System.out;

    /** Where launched JVMs' output (each line prefixed with the JVM's name) and the trace's echo go; null: nowhere. */
    public JdiDriver output(PrintStream out) {
        this.out = out;
        return this;
    }

    /**
     * Launches {@code main} (a class name and its arguments) in a new JVM under this debugger, and starts it.
     * {@code jvmOptions} is one string, split at spaces by the launcher; a part may be put in double quotes.
     */
    public Target launch(String name, String main, String jvmOptions) throws Exception {
        return launch(name, main, jvmOptions, '"');
    }

    /**
     * As {@link #launch(String, String, String)}, with each of {@code jvmOptions} passed to the JVM as it is, spaces and
     * quotes included.
     */
    public Target launch(String name, String main, List<String> jvmOptions) throws Exception {
        // The launcher splits the command line at spaces, except within its quote character: quote each option with
        // one that none of them contains.
        char quote = 0;
        for (char q : new char[] {'"', '\'', '\u0001'}) {
            if (jvmOptions.stream().noneMatch(o -> o.indexOf(q) >= 0)) {
                quote = q;
                break;
            }
        }
        if (quote == 0) {
            throw new IllegalArgumentException("JVM options using every quote character there is: " + jvmOptions);
        }
        boolean windows = java.io.File.separatorChar == '\\';
        StringBuilder options = new StringBuilder();
        for (String o : jvmOptions) {
            options.append(options.length() == 0 ? "" : " ")
                    .append(quote)
                    .append(windows ? windowsArgument(o) : o)
                    .append(quote);
        }
        return launch(name, main, options.toString(), quote);
    }

    /**
     * {@code o} as the new JVM's C runtime reads it back from a Windows command line. The launcher hands each option to
     * the process launcher, which joins them into one command line (quoting one with a space) but leaves a {@code "}
     * inside an option as it is, so the C runtime takes it as a quote and drops it. Escaped as its rules have it: a
     * {@code "} as {@code \"}, and the backslashes just before one doubled.
     */
    static String windowsArgument(String o) {
        StringBuilder b = new StringBuilder(o.length() + 8);
        int slashes = 0;
        for (int i = 0; i < o.length(); i++) {
            char ch = o.charAt(i);
            if (ch == '\\') {
                slashes++;
            } else {
                if (ch == '"') {
                    b.append("\\".repeat(slashes + 1));
                }
                slashes = 0;
            }
            b.append(ch);
        }
        return b.toString();
    }

    private Target launch(String name, String main, String jvmOptions, char quote) throws Exception {
        LaunchingConnector c = Bootstrap.virtualMachineManager().defaultConnector();
        Map<String, Connector.Argument> a = c.defaultArguments();
        a.get("main").setValue(main);
        a.get("options").setValue(jvmOptions);
        a.get("quote").setValue(String.valueOf(quote));
        VirtualMachine vm = c.launch(a);
        Target t = new Target(name, vm);
        pump(name, vm.process().getInputStream());
        pump(name, vm.process().getErrorStream());
        // A launched JVM starts suspended, by its VMStartEvent's set (suspend all), which the event loop resumes. Not
        // vm.resume() here as well: with a slow event loop that let the JVM run and suspend its main thread at the
        // target's class-prepare, then the loop's late resume of the start set resumed every thread, that one too,
        // before its breakpoints were set.
        start(t);
        return t;
    }

    /** Attaches to a JVM listening for a debugger at host:port, retrying until it does or {@code timeout} passes. */
    public Target attach(String name, String host, int port, Duration timeout) throws Exception {
        AttachingConnector c = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                .filter(x -> x.transport().name().equals("dt_socket"))
                .findFirst()
                .orElseThrow();
        Map<String, Connector.Argument> a = c.defaultArguments();
        a.get("hostname").setValue(host);
        a.get("port").setValue(Integer.toString(port));
        long deadline = System.nanoTime() + timeout.toNanos();
        for (; ; ) {
            try {
                VirtualMachine vm = c.attach(a);
                Target t = new Target(name, vm);
                start(t);
                return t;
            } catch (java.io.IOException e) {
                if (System.nanoTime() > deadline) throw e;
                Thread.sleep(100);
            }
        }
    }

    private volatile long eventLoopDelay;

    /** Tests: each JVM's event loop starts this late, as it can on a loaded machine. */
    JdiDriver eventLoopDelay(Duration delay) {
        this.eventLoopDelay = delay.toMillis();
        return this;
    }

    /**
     * A new probe at {@code where}, armed in every JVM (now and later attached). Configure it, then launch or attach:
     * in a JVM that runs already it is live at once, and may be hit before it is configured. For one of those, use
     * {@link #probe(String, Consumer)}.
     */
    public Probe probe(String where) {
        return probe(where, p -> {});
    }

    /** As {@link #probe(String)}, configured by {@code configure} before it is armed anywhere. */
    public Probe probe(String where, Consumer<Probe> configure) {
        Probe p = new Probe(this, where);
        configure.accept(p);
        probes.add(p);
        for (Target t : targets) t.arm(p);
        return p;
    }

    /** The next hit {@code p} held, or an exception if none comes within {@code timeout}. */
    public Hit await(Probe p, Duration timeout) throws InterruptedException {
        Hit h = p.held.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (h == null)
            throw new IllegalStateException(
                    "no hit at " + p.where + " within " + timeout + "; trace " + trace.size() + " entries");
        return h;
    }

    /** Every hit traced so far, oldest first: "+ms jvm thread place [note]". */
    public List<String> trace() {
        synchronized (trace) {
            return new ArrayList<>(trace);
        }
    }

    /** The JVMs launched and attached so far, in that order. */
    public List<Target> targets() {
        return List.copyOf(targets);
    }

    /** Releases every held thread and lets the JVMs go (a launched JVM is ended, an attached one keeps running). */
    @Override
    public void close() {
        for (Target t : targets) t.close();
    }

    void record(String s) {
        String line = String.format("+%d ms %s", (System.nanoTime() - t0) / 1_000_000, s);
        trace.add(line);
        PrintStream o = out;
        if (o != null) o.println("[jdi] " + line);
    }

    private void pump(String name, InputStream in) {
        Thread t = new Thread(
                () -> {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(in))) {
                        for (String line; (line = r.readLine()) != null; ) {
                            PrintStream o = out;
                            if (o != null) o.println("[" + name + "] " + line);
                        }
                    } catch (Exception ignored) {
                    }
                },
                "jdi-out-" + name);
        t.setDaemon(true);
        t.start();
    }

    private void start(Target t) {
        targets.add(t);
        for (Probe p : probes) t.arm(p);
        Thread loop = new Thread(t::events, "jdi-events-" + t.name);
        loop.setDaemon(true);
        loop.start();
    }

    /** One JVM under the debugger. */
    public final class Target {
        private final String name;
        private final VirtualMachine vm;
        private final Set<String> watchedClasses = new HashSet<>();
        private final Set<String> armed = new HashSet<>(); // probe+type pairs already armed
        private final Set<ThreadReference> held = Collections.synchronizedSet(new HashSet<>());
        volatile boolean dead;

        Target(String name, VirtualMachine vm) {
            this.name = name;
            this.vm = vm;
        }

        /** The name it was launched or attached under. */
        public String name() {
            return name;
        }

        public VirtualMachine vm() {
            return vm;
        }

        /** Whether it has ended, or let go of the debugger. */
        public boolean dead() {
            return dead;
        }

        synchronized void arm(Probe p) {
            if (dead) return;
            try {
                armIn(p);
            } catch (com.sun.jdi.VMDisconnectedException e) {
                dead = true; // It has ended, and its event loop is yet to see it.
            }
        }

        private void armIn(Probe p) {
            if (watchedClasses.add(p.className)) {
                ClassPrepareRequest cp = vm.eventRequestManager().createClassPrepareRequest();
                cp.addClassFilter(p.className);
                cp.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD); // armed before the class's code can run
                cp.enable();
            }
            for (ReferenceType rt : vm.classesByName(p.className)) arm(p, rt);
        }

        synchronized void arm(Probe p, ReferenceType rt) {
            if (!armed.add(System.identityHashCode(p) + "@" + rt.classLoader() + "/" + rt.name())) return;
            try {
                List<Location> locs = new ArrayList<>();
                if (p.line > 0) {
                    locs.addAll(rt.locationsOfLine(p.line));
                } else if (!p.exit) {
                    for (Method m : rt.methodsByName(p.method)) if (m.location() != null) locs.add(m.location());
                } else {
                    MethodExitRequest r = vm.eventRequestManager().createMethodExitRequest();
                    r.addClassFilter(rt);
                    r.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                    r.putProperty("probe", p);
                    r.enable();
                }
                if (locs.isEmpty() && !p.exit) record(name + " - " + p.where + ": no such place in " + rt.name());
                for (Location l : locs) {
                    BreakpointRequest r = vm.eventRequestManager().createBreakpointRequest(l);
                    r.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                    r.putProperty("probe", p);
                    r.enable();
                }
            } catch (AbsentInformationException e) {
                record(name + " - " + p.where + ": " + rt.name() + " has no line numbers");
            }
        }

        void events() {
            try {
                if (eventLoopDelay > 0) Thread.sleep(eventLoopDelay); // tests: a loop slow to start, as under load
                for (; ; ) {
                    EventSet set = vm.eventQueue().remove();
                    boolean resume = true;
                    for (Event e : set) {
                        if (e instanceof ClassPrepareEvent cpe) {
                            for (Probe p : probes)
                                if (p.className.equals(cpe.referenceType().name())) arm(p, cpe.referenceType());
                        } else if (e instanceof BreakpointEvent || e instanceof MethodExitEvent) {
                            Probe p = (Probe) e.request().getProperty("probe");
                            if (p != null && p.hit(this, (LocatableEvent) e)) resume = false;
                        } else if (e instanceof VMDeathEvent || e instanceof VMDisconnectEvent) {
                            dead = true;
                            return;
                        }
                    }
                    if (resume) set.resume();
                }
            } catch (InterruptedException | com.sun.jdi.VMDisconnectedException e) {
                dead = true;
            }
        }

        void close() {
            if (dead) return;
            try {
                synchronized (held) {
                    for (ThreadReference t : held) t.resume();
                    held.clear();
                }
                if (vm.process() != null) vm.exit(0);
                else vm.dispose();
            } catch (Exception ignored) {
            }
            dead = true;
        }
    }

    /** A place to stop at, and what to do there. */
    public static final class Probe {
        final JdiDriver driver;
        final String where;
        final String className;
        final String method;
        final int line;
        final boolean exit;
        private Pattern thread;
        private Predicate<Hit> when = h -> true;
        private int nth = 0; // 0: every matching hit acts
        private int limit = Integer.MAX_VALUE;
        private boolean trace, hold;
        private Consumer<Hit> then;
        private final AtomicInteger matched = new AtomicInteger();
        private final AtomicInteger acted = new AtomicInteger();
        final BlockingQueue<Hit> held = new LinkedBlockingQueue<>();

        Probe(JdiDriver driver, String where) {
            this.driver = driver;
            this.where = where;
            String w = where;
            boolean ex = false;
            if (w.endsWith(":exit")) {
                ex = true;
                w = w.substring(0, w.length() - ":exit".length());
            }
            int hash = w.indexOf('#'), colon = w.lastIndexOf(':');
            if (hash > 0) {
                className = w.substring(0, hash);
                method = w.substring(hash + 1);
                line = 0;
            } else if (colon > 0 && !ex) {
                className = w.substring(0, colon);
                method = null;
                line = Integer.parseInt(w.substring(colon + 1));
            } else {
                throw new IllegalArgumentException(
                        "a probe is Class:line, Class#method or Class#method:exit: " + where);
            }
            exit = ex;
        }

        /** Only threads whose names match {@code regex} (the whole name). */
        public Probe thread(String regex) {
            thread = Pattern.compile(regex);
            return this;
        }

        /** Only hits that pass {@code p} (called with the thread stopped; it may read values). */
        public Probe when(Predicate<Hit> p) {
            when = p;
            return this;
        }

        /** Only the nth matching hit (from 1) acts. */
        public Probe nth(int n) {
            nth = n;
            return this;
        }

        /** At most {@code n} hits act. */
        public Probe limit(int n) {
            limit = n;
            return this;
        }

        public Probe trace() {
            trace = true;
            return this;
        }

        public Probe hold() {
            hold = true;
            return this;
        }

        public Probe then(Consumer<Hit> action) {
            then = action;
            return this;
        }

        /** How many hits have acted so far. */
        public int hits() {
            return acted.get();
        }

        /** Returns true if the thread is to stay stopped. */
        boolean hit(Target t, LocatableEvent e) {
            if (e instanceof MethodExitEvent me && !me.method().name().equals(method)) return false;
            ThreadReference th = e.thread();
            if (thread != null && !thread.matcher(th.name()).matches()) return false;
            Hit h = new Hit(t, e);
            try {
                if (!when.test(h)) return false;
            } catch (RuntimeException | AssertionError x) {
                driver.record(t.name + " " + th.name() + " " + where + ": predicate failed: " + x);
                return false;
            }
            int n = matched.incrementAndGet();
            if (nth > 0 && n != nth) return false;
            if (acted.get() >= limit) return false;
            acted.incrementAndGet();
            if (trace || hold) driver.record(t.name + " " + th.name() + " " + h.place() + (hold ? " (held)" : ""));
            if (then != null) {
                try {
                    then.accept(h);
                } catch (RuntimeException | AssertionError x) {
                    driver.record(t.name + " " + th.name() + " " + where + ": action failed: " + x);
                }
            }
            if (hold) {
                t.held.add(th);
                held.add(h);
                return true;
            }
            return false;
        }
    }

    /** One thread stopped at a probe. Read its frame while it's stopped; then {@link #resume()} it if held. */
    public static final class Hit {
        final Target target;
        final LocatableEvent event;
        private final ThreadReference thread;
        private final Location location;

        Hit(Target target, LocatableEvent event) {
            this.target = target;
            this.event = event;
            this.thread = event.thread();
            this.location = event.location();
        }

        public Target target() {
            return target;
        }

        public VirtualMachine vm() {
            return target.vm;
        }

        /** The stopped thread. */
        public ThreadReference thread() {
            return thread;
        }

        /** Where it is stopped. */
        public Location location() {
            return location;
        }

        public String threadName() {
            return thread.name();
        }

        public String place() {
            return location.declaringType().name() + "#" + location.method().name() + ":" + location.lineNumber()
                    + (event instanceof MethodExitEvent ? " (exit)" : "");
        }

        /**
         * A value from the stopped frame, as a Java value (boxed primitive, String, or the {@link ObjectReference};
         * null for null). A path starts at {@code this}, {@code argN}, {@code ret} (at an exit) or a local variable's
         * name, and follows fields by name: {@code "arg0.hdr.type"}, {@code "this.self.myid"}.
         */
        public Object value(String path) {
            String[] parts = path.split("\\.");
            Value v;
            try {
                StackFrame f = thread.frame(0);
                String first = parts[0];
                if (first.equals("this")) {
                    v = f.thisObject();
                } else if (first.equals("ret")) {
                    v = ((MethodExitEvent) event).returnValue();
                } else if (first.startsWith("arg") && first.length() > 3 && Character.isDigit(first.charAt(3))) {
                    v = f.getArgumentValues().get(Integer.parseInt(first.substring(3)));
                } else {
                    LocalVariable lv = f.visibleVariableByName(first);
                    if (lv == null) throw new IllegalArgumentException("no variable " + first + " at " + place());
                    v = f.getValue(lv);
                }
            } catch (IncompatibleThreadStateException | AbsentInformationException e) {
                throw new IllegalStateException(e);
            }
            for (int i = 1; i < parts.length; i++) {
                if (v == null) return null;
                ObjectReference o = (ObjectReference) v;
                Field fd = o.referenceType().fieldByName(parts[i]);
                if (fd == null)
                    throw new IllegalArgumentException(
                            "no field " + parts[i] + " in " + o.referenceType().name());
                v = o.getValue(fd);
            }
            return javaValue(v);
        }

        /** The stopped thread's stack, top first, at most {@code depth} frames. */
        public String stack(int depth) {
            StringBuilder b = new StringBuilder();
            try {
                List<StackFrame> frames = thread.frames();
                for (int i = 0; i < Math.min(depth, frames.size()); i++) {
                    Location l = frames.get(i).location();
                    b.append("\n    at ")
                            .append(l.declaringType().name())
                            .append('.')
                            .append(l.method().name())
                            .append(':')
                            .append(l.lineNumber());
                }
            } catch (IncompatibleThreadStateException e) {
                b.append(" (not suspended)");
            }
            return b.toString();
        }

        /** Calls a static method in the stopped JVM, on this thread (which must be stopped at the hit). */
        public Object invokeStatic(String className, String method, Value... args) throws Exception {
            ClassType c = (ClassType) target.vm.classesByName(className).get(0);
            Method m = c.methodsByName(method).get(0);
            return javaValue(c.invokeMethod(thread, m, List.of(args), ClassType.INVOKE_SINGLE_THREADED));
        }

        /** Lets a held thread run on. */
        public void resume() {
            if (target.held.remove(thread)) thread.resume();
        }

        static Object javaValue(Value v) {
            if (v == null) return null;
            if (v instanceof StringReference s) return s.value();
            if (v instanceof com.sun.jdi.BooleanValue b) return b.value();
            if (v instanceof com.sun.jdi.CharValue c) return c.value();
            if (v instanceof com.sun.jdi.LongValue l) return l.value();
            if (v instanceof com.sun.jdi.DoubleValue d) return d.value();
            if (v instanceof com.sun.jdi.FloatValue f) return f.value();
            if (v instanceof PrimitiveValue p) return p.intValue(); // byte, short, int
            if (v instanceof ArrayReference a) return a;
            return v;
        }
    }
}
