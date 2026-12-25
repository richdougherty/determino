package nz.rd.determino.internal.sandbox;

import java.io.PrintStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import nz.rd.determino.Fault;
import nz.rd.determino.internal.engine.Body;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.internal.sandbox.Nodes.Node;

/**
 * The program's threads as the run sees them: starting one (as a context of the engine), joining it, its state, its
 * id, its group and its stack trace in the program's own terms, and what happens to an exception nobody caught. Each
 * node is its own JVM here, with its own thread groups and its own count of thread ids. A thread's {@code Thread}
 * object is the program's; the context that runs it is the engine's, and this class keeps the two together.
 */
public final class Threads {
    /** The name the JDK gives a thread nobody named. */
    private static final java.util.regex.Pattern UNNAMED = java.util.regex.Pattern.compile("Thread-\\d+");

    private final Machine machine;

    Threads(Machine machine) {
        this.machine = machine;
    }

    /** {@code -Ddetermino.debug.stackTraces=true}: print the stack of anything a guest thread threw. */
    private static final boolean TRACES = SystemProperties.flag(SystemProperties.DEBUG_STACK_TRACES, false);

    final Map<Thread, Ctx> ctxOf = new IdentityHashMap<>();

    private final Map<Thread, Ctx> started = new IdentityHashMap<>();
    /** How many threads the run has started, the first thread included ({@code ThreadMXBean.getTotalStartedThreadCount}). */
    private long startedSoFar = 1;

    private final Map<String, Thread> threads = new HashMap<>();

    private final Set<String> endedThreads = new HashSet<>();

    /** The carrier of each thread whose code is running: it has the thread's thread-locals. */
    private final Map<String, Thread> carriers = new ConcurrentHashMap<>();

    /** {@code ctx}'s code begins, on the carrier that calls this. */
    void carried(Ctx ctx) {
        carriers.put(ctx.id(), Thread.currentThread());
    }

    /** {@code ctx}'s code has ended, and its thread-locals with it: its carrier may be another run's from now on. */
    void left(Ctx ctx) {
        carriers.remove(ctx.id());
    }

    /**
     * Every thread of the run that has started and not ended, as a thread dump has it: its name, its state and where
     * it is in the program's own code. Takes no step, so recording doesn't change the run.
     */
    String threadReport(Ctx ctx) {
        return threadReport(ctx, currentThread(ctx));
    }

    /**
     * The same from a thread outside the run ({@code me} null), while it runs: a snapshot. Best effort: it reads
     * what the run's own threads change, so a report that tripped over a change is tried again.
     */
    String threadReport(Ctx ctx, Thread me) {
        StringBuilder out = new StringBuilder();
        if (me == null) {
            for (Map.Entry<Thread, Ctx> e : new ArrayList<>(ctxOf.entrySet())) {
                Ctx target = e.getValue();
                if (ctx.ended(target)) {
                    continue;
                }
                out.append('"')
                        .append(target.name())
                        .append("\" ")
                        .append(stateOf(ctx, target))
                        .append('\n');
                for (StackTraceElement f : programFrames(ctx.stackOf(target))) {
                    out.append("    at ").append(f).append('\n');
                }
            }
            return out.toString();
        }
        List<Thread> all = new ArrayList<>();
        all.add(me);
        for (Thread t : started.keySet()) {
            if (t != me) {
                all.add(t);
            }
        }
        for (Thread t : all) {
            Ctx target = t == me ? ctx : ctxOf.get(t);
            if (target == null || target != ctx && ctx.ended(target)) {
                continue;
            }
            Thread.State state = target == ctx ? Thread.State.RUNNABLE : stateOf(ctx, target);
            out.append('"').append(target.name()).append("\" ").append(state).append('\n');
            for (StackTraceElement e : stackTrace(ctx, t)) {
                if (!e.getClassName().equals("java.lang.Thread")
                        || !e.getMethodName().equals("getStackTrace")) {
                    out.append("    at ").append(e).append('\n');
                }
            }
        }
        return out.toString();
    }

    /**
     * The JDK copies a new thread's inheritable thread-locals from the thread that constructs it, into the
     * {@code Thread}; a run's thread is its carrier, made later by whichever carrier first passed it the baton, so
     * the carrier takes over the {@code Thread}'s copy ({@code null}: none, never the host's).
     */
    static void inherit(Thread from) {
        if (INHERITABLE != null) {
            INHERITABLE.set(Thread.currentThread(), from == null ? null : INHERITABLE.get(from));
        }
    }

    static {
        // Before the engine makes the carrier a run's thread: its own thread-local is set after this.
        nz.rd.determino.internal.engine.Engine.beforeCarrierIsReused(Threads::fresh);
    }

    /** Loads this class, so that carriers are made fresh from the first run on. */
    static void init() {}

    /**
     * Makes the carrier as a thread just started is: no thread-locals, and {@code ThreadLocalRandom}'s seed and probe
     * unset. A carrier runs one run's thread after another, and the thread-locals of classes outside the sandbox (the
     * JDK's own) are the same objects in every run: a run must not find what an earlier one left in them.
     */
    private static void fresh() {
        Thread carrier = Thread.currentThread();
        if (LOCALS != null) {
            LOCALS.set(carrier, null);
        }
        if (RANDOM_SEED != null && RANDOM_PROBE != null && RANDOM_SECONDARY != null) {
            RANDOM_SEED.set(carrier, 0L);
            RANDOM_PROBE.set(carrier, 0);
            RANDOM_SECONDARY.set(carrier, 0);
        }
    }

    /**
     * A write through {@code sun.misc.Unsafe} to a field of a thread of the run, as thread pools (JBoss Threads) do to leave
     * a thread as new for its next task: {@code null} for the current thread's thread-locals, or any thread's context
     * class loader. Returns whether it was one of these. Another write to a {@code Thread} is refused, as for the JDK's
     * other objects.
     */
    boolean putField(Ctx ctx, Thread t, String field, Object value) {
        if (!ctxOf.containsKey(t) && t != currentThread(ctx)) {
            return false; // Not started, or not the run's.
        }
        VarHandle locals =
                switch (field) {
                    case "threadLocals" -> LOCALS;
                    case "inheritableThreadLocals" -> INHERITABLE;
                    default -> null;
                };
        if (locals != null && value == null && t == currentThread(ctx) && nz.rd.determino.internal.engine.Engine.onCarrier()) {
            // They are in the carrier; the engine and the sandbox keep nothing there between steps.
            locals.set(Thread.currentThread(), null);
            return true;
        }
        if (field.equals("contextClassLoader") && (value == null || value instanceof ClassLoader)) {
            t.setContextClassLoader((ClassLoader) value);
            return true;
        }
        return false;
    }

    private static final VarHandle INHERITABLE = inheritable();
    private static final VarHandle LOCALS = threadField("threadLocals", "java.lang.ThreadLocal$ThreadLocalMap");
    private static final VarHandle RANDOM_SEED = threadField("threadLocalRandomSeed", null);
    private static final VarHandle RANDOM_PROBE = threadField("threadLocalRandomProbe", null);
    private static final VarHandle RANDOM_SECONDARY = threadField("threadLocalRandomSecondarySeed", null);

    /** A field of {@code Thread} by name, or null where the JDK can't be opened or has no such field. */
    private static VarHandle threadField(String name, String type) {
        try {
            MethodHandles.Lookup lookup = Rt.trustedLookup();
            if (lookup == null) {
                return null;
            }
            Class<?> t =
                    type != null ? Class.forName(type) : name.equals("threadLocalRandomSeed") ? long.class : int.class;
            return lookup.findVarHandle(Thread.class, name, t);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static VarHandle inheritable() {
        try {
            MethodHandles.Lookup lookup = Rt.trustedLookup();
            return lookup == null
                    ? null
                    : lookup.findVarHandle(
                            Thread.class,
                            "inheritableThreadLocals",
                            Class.forName("java.lang.ThreadLocal$ThreadLocalMap"));
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    void threadStart(Ctx ctx, Thread t) {
        String label = labelOf(t);
        machine.drain(ctx);
        // Before it starts: whether it has is what another thread that has it may see, or start it itself.
        ctx.step(machine.nativeCall(
                Op.change("start " + (label == null ? unnamed(ctx) : label), startOf(ctx, t))));
        if (ctxOf.containsKey(t)) { // The first thread too, which nothing started.
            throw VirtualThreads.isVirtual(t)
                    ? new IllegalThreadStateException("Already started")
                    : new IllegalThreadStateException();
        }
        if (machine.faults.fault(ctx, Fault.THREAD_START, "start of " + t.getName())) {
            throw (OutOfMemoryError) Faults.create(Fault.THREAD_START); // The thread is never started.
        }
        Ctx child = ctx.spawn(
                label,
                carrying(c -> {
                    Thread.currentThread()
                            .setContextClassLoader(
                                    machine.world.nodes.node(c).loader); // The node's, as its JVM's application loader.
                    inherit(t); // What t inherited from the thread that made it, when it was made (not from whoever
                    // made the carrier).
                    machine.virtualThreads.began(c);
                    try {
                        t.run();
                    } catch (Throwable e) {
                        if (e instanceof Error && e.getClass().getName().startsWith("nz.rd.determino.")) {
                            throw e; // The run is over: unwind.
                        }
                        if (TRACES) {
                            e.printStackTrace();
                        }
                        String own = handlerOf(c, t), byDefault = defaultHandlerOf(c);
                        machine.shareInOrder(
                                c, Op.use("look for an uncaught-exception handler", own).using(byDefault), own);
                        machine.acquire(c, byDefault.intern());
                        // As the JVM: the thread's own getUncaughtExceptionHandler, if its class overrides it.
                        Thread.UncaughtExceptionHandler h = ThreadsRt.overriding(
                                                t.getClass(),
                                                "getUncaughtExceptionHandler",
                                                MethodType.methodType(Thread.UncaughtExceptionHandler.class))
                                        != null
                                ? t.getUncaughtExceptionHandler()
                                : handlers.get(t);
                        if (h == null) {
                            ThreadGroup g =
                                    programsGroup(t.getThreadGroup()); // As the JVM: the thread's, else its group's.
                            h = g != null ? g : groups(c).defaultHandler;
                        }
                        if (h != null) {
                            try {
                                h.uncaughtException(
                                        t, e); // The program's own handler, on the dying thread, as the JVM calls it.
                            } catch (Throwable x) {
                                if (x instanceof Error && x.getClass().getName().startsWith("nz.rd.determino.")) {
                                    throw x; // The run is over: unwind.
                                }
                                // As the JVM: what the handler throws is ignored.
                            }
                        } else {
                            diesOf(c, t, e);
                        }
                    }
                    machine.output.endLine(c);
                    machine.world.nodes.threadEnds(c, t);
                    machine.drain(c);
                    endedThreads.add(c.id());
                    if (machine.heap.collector != null) {
                        machine.heap.collector.ended(c.id());
                    }
                    machine.virtualThreads.ended(c);
                }),
                t.isDaemon() || machine.world.nodes.ofACluster()); // A cluster's run ends with its harness, not its nodes.
        child.asksForStack(stackAskedFor(t));
        machine.world.nodes.enter(child, machine.world.nodes.node(ctx));
        machine.started(ctx, child);
        startedSoFar++;
        machine.compiler.loadBarrier(child); // Its loads see at least what its parent's start did.
        machine.virtualThreads.made(child, t);
        started.put(t, child);
        ctxOf.put(t, child);
        threads.put(child.id(), t);
    }

    /**
     * What a thread's name says in schedules, or null for its place: the JVM numbers unnamed threads from a counter shared
     * by the whole host.
     */
    private static String labelOf(Thread t) {
        return t.getName().isEmpty() || UNNAMED.matcher(t.getName()).matches() ? null : t.getName();
    }

    /** What an unnamed thread that {@code ctx} starts now will be called: its place. */
    private static String unnamed(Ctx ctx) {
        return ctx.nextChild();
    }

    /** What {@code t}'s start changes, and what asks whether it has started uses. */
    Op.Unsaid startOf(Ctx ctx, Thread t) {
        return new Op.Unsaid("start of thread " + threadId(ctx, t) + " of " + machine.world.nodes.node(ctx).name);
    }

    /**
     * What {@code t} was started as, for a call that asks: {@code op} with its id, if it has been, or a step that finds it
     * hasn't.
     */
    Ctx lookForStarted(Ctx ctx, Thread t, String what) {
        Ctx target = ctxOf.get(t);
        if (target == null) {
            ctx.step(Op.use(what, startOf(ctx, t)));
            target = ctxOf.get(t); // Started while this waited for its turn, perhaps.
        }
        return target;
    }

    /**
     * Where a thread of the run is, in the program's own terms: its carrier's stack with the sandbox's frames taken
     * out (the hooks on top, the engine and the carrier below), surrogate JDK classes under their own names, and the
     * rewriter's helper methods gone. Empty for a thread that hasn't started or has ended, as the JVM's is.
     */
    StackTraceElement[] stackTrace(Ctx ctx, Thread t) {
        boolean self = t == currentThread(ctx);
        Ctx target = self ? ctx : ctxOf.get(t);
        if (target == null || (!self && ctx.ended(target))) {
            return new StackTraceElement[0];
        }
        StackTraceElement[] raw = self ? Thread.currentThread().getStackTrace() : ctx.stackOf(target);
        List<StackTraceElement> out = new ArrayList<>();
        if (self) {
            out.add(new StackTraceElement("java.lang.Thread", "getStackTrace", "Thread.java", -1));
        }
        out.addAll(programFrames(raw));
        return out.toArray(new StackTraceElement[0]);
    }

    /** A carrier's frames, the program's only: the sandbox's taken out, surrogate JDK classes under their own names. */
    List<StackTraceElement> programFrames(StackTraceElement[] raw) {
        return programFrames(raw, name -> machine.program.frameIsCopy(name));
    }

    /**
     * {@link #programFrames(StackTraceElement[])}, with {@code copy} saying whether the run has a copy of a JDK class
     * (by internal name).
     */
    static List<StackTraceElement> programFrames(StackTraceElement[] stack, Predicate<String> copy) {
        StackTraceElement[] raw = initialisers(stack);
        List<StackTraceElement> out = new ArrayList<>();
        boolean inProgram = false;
        for (int i = 0; i < raw.length; i++) {
            StackTraceElement e = raw[i];
            String c = e.getClassName();
            boolean ours = FRAMES.ours(e);
            if (!inProgram) {
                // On top: the JVM's own getStackTrace, the hook the thread is in, the engine parking it (through
                // the host's LockSupport, a class the run may have a copy of too). A copy of a JDK class shows the
                // JDK's name, but is the program's: the run's loader defined it, in no module, where the JDK's own
                // classes are in theirs (java.base).
                if (ours || jdkNamed(c) && (e.getModuleName() != null || !copy.test(c.replace('.', '/')))) {
                    continue;
                }
                inProgram = true;
            } else if (ours) {
                break; // Below: the machine's thread body, the engine, the carrier.
            }
            if (hidden(raw, i)) {
                continue;
            }
            out.add(shown(e));
        }
        return out;
    }

    /**
     * The stack with each static initialiser that the run called ({@link SiteRewriter#INIT_BODY}) as a JVM shows it:
     * {@code <clinit>}, right above the program's code that needed the class, without the sandbox's frames between.
     */
    private static StackTraceElement[] initialisers(StackTraceElement[] raw) {
        List<StackTraceElement> out = null;
        for (int i = 0; i < raw.length; i++) {
            StackTraceElement e = raw[i];
            if (!e.getMethodName().equals(SiteRewriter.INIT_BODY)) {
                if (out != null) {
                    out.add(e);
                }
                continue;
            }
            if (out == null) {
                out = new ArrayList<>(List.of(raw).subList(0, i));
            }
            out.add(new StackTraceElement(
                    e.getClassLoaderName(),
                    e.getModuleName(),
                    e.getModuleVersion(),
                    e.getClassName(),
                    "<clinit>",
                    e.getFileName(),
                    e.getLineNumber()));
            int next = i + 1;
            while (next < raw.length && (FRAMES.ours(raw[next]) || raw[next].getModuleName() != null)) {
                next++;
            }
            if (next < raw.length) { // Else the run's first class: only the sandbox called it.
                i = next - 1;
            }
        }
        return out == null ? raw : out.toArray(new StackTraceElement[0]);
    }

    /**
     * Whether frame {@code i} isn't one the program would see on a JVM: a helper method the rewriter added, or
     * reflection's frames ({@code Method.invoke}, the accessor under it) where the sandbox calls the program
     * reflectively (its entry point, a node's call), which are reflection's frames down to one of the sandbox's. The
     * program's own reflective calls show, as on a JVM.
     */
    private static boolean hidden(StackTraceElement[] raw, int i) {
        if (raw[i].getMethodName().startsWith("$determino$")) {
            return true;
        }
        int j = i;
        while (j < raw.length && reflective(raw[j])) {
            j++;
        }
        return j > i && (j == raw.length || FRAMES.ours(raw[j]));
    }

    private static boolean reflective(StackTraceElement frame) {
        String c = frame.getClassName();
        return c.startsWith("jdk.internal.reflect.")
                || c.equals("java.lang.reflect.Method") && frame.getMethodName().equals("invoke");
    }

    /**
     * A frame as the program sees it: under its own class's name ({@link FRAMES#name}), with the module's name if the
     * class has one ({@code java.base/java.lang.Thread.run}, as a JVM prints it) and no loader's: the run's loader is
     * unnamed, and a rebuilt frame with a loader's name would print it.
     */
    @SuppressWarnings("deprecation")
    private static StackTraceElement shown(StackTraceElement e) {
        return new StackTraceElement(
                null,
                e.getModuleName(),
                null,
                FRAMES.name(e.getClassName()),
                e.getMethodName(),
                e.getFileName(),
                e.getLineNumber());
    }

    private static boolean jdkNamed(String className) {
        return className.startsWith("java.") || className.startsWith("jdk.") || className.startsWith("sun.");
    }

    /**
     * What a throwable's stack is to the program: where it was made and what the program called to get there, the
     * JDK's frames on top included (a {@code NumberFormatException} was made in {@code Integer.parseInt}), and none of
     * the sandbox's below the program ({@link #FRAMES}: the entry point's invocation, the engine, the carrier). Unlike
     * {@link #programFrames}, the JDK's frames on top stay.
     */
    static StackTraceElement[] throwableFrames(StackTraceElement[] stack) {
        StackTraceElement[] raw = initialisers(stack);
        List<StackTraceElement> out = new ArrayList<>();
        boolean inProgram = false;
        for (int i = 0; i < raw.length; i++) {
            StackTraceElement e = raw[i];
            boolean ours = FRAMES.ours(e);
            if (!inProgram) {
                // A hook's own throw (the sandbox's frames on top): the program's first frame says where it reached.
                if (ours || hidden(raw, i)) {
                    continue;
                }
                inProgram = true;
            } else if (ours) {
                break;
            }
            if (hidden(raw, i)) {
                continue;
            }
            out.add(shown(e));
        }
        return out.toArray(new StackTraceElement[0]);
    }

    /** {@code Throwable}'s own stack, cause and suppressed exceptions, read without calling a method a subclass may override. */
    private static final MethodHandle OUR_STACK_TRACE;

    static final VarHandle STACK_TRACE;

    private static final VarHandle CAUSE, SUPPRESSED;

    static {
        MethodHandles.Lookup l = Rt.trustedLookup();
        try {
            OUR_STACK_TRACE = l.findSpecial(
                    Throwable.class,
                    "getOurStackTrace",
                    MethodType.methodType(StackTraceElement[].class),
                    Throwable.class);
            STACK_TRACE = l.findVarHandle(Throwable.class, "stackTrace", StackTraceElement[].class);
            CAUSE = l.findVarHandle(Throwable.class, "cause", Throwable.class);
            SUPPRESSED = l.findVarHandle(Throwable.class, "suppressedExceptions", List.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Before the program asks a throwable for its stack, or prints it ({@code Rt.throwableStack}): the JDK's methods
     * print what {@code Throwable}'s own field holds once it has been made, so it holds the program's view of the stack.
     * A printing shows the causes and the suppressed exceptions too, so each of theirs is made as well. Through
     * {@code Throwable}'s own fields and its private {@code getOurStackTrace}, as the JDK's printing reads them: a
     * subclass's {@code getStackTrace}, {@code setStackTrace} or {@code getCause} is the program's code, not to be run
     * from a hook (a JVM's printing calls none but {@code getCause}). A throwable whose stack isn't writable keeps it.
     */
    static void throwableView(Throwable t, boolean wholeChain) {
        Map<Throwable, Boolean> seen = new IdentityHashMap<>();
        for (Throwable x = t; x != null && seen.put(x, Boolean.TRUE) == null; x = wholeChain ? causeOf(x) : null) {
            try {
                StackTraceElement[] raw = (StackTraceElement[]) OUR_STACK_TRACE.invokeExact(x);
                if (STACK_TRACE.getVolatile(x) != null) {
                    STACK_TRACE.setVolatile(x, throwableFrames(raw));
                }
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IllegalStateException(e);
            }
            if (wholeChain && SUPPRESSED.getVolatile(x) instanceof List<?> suppressed) {
                for (Object s : suppressed.toArray()) {
                    throwableView((Throwable) s, true);
                }
            }
        }
    }

    private static Throwable causeOf(Throwable t) {
        Throwable cause = (Throwable) CAUSE.getVolatile(t);
        return cause == t ? null : cause;
    }

    /**
     * The sandbox's frames, told from the program's: determino's own classes (the program's calls to
     * {@link nz.rd.determino.Guest} are rewritten to {@link GuestRt}, which is one); among the program's, reflection's
     * and the rewriter's helper methods are not shown; and a surrogate JDK class goes by its own name. What the engine shows of a stack (what a thread threw, where one
     * blocked outside the run's control) and {@code Thread.getStackTrace} both go by this.
     */
    static final Engine.Frames FRAMES = new Engine.Frames() {
        @Override
        public boolean ours(StackTraceElement frame) {
            String c = frame.getClassName();
            return c.startsWith("nz.rd.determino.");
        }

        @Override
        public boolean hidden(StackTraceElement frame) {
            // Reflection's (the JDK's {@code Method.invoke}, which the entry point is called through, and under it the
            // accessor the JVM makes), and the rewriter's helper methods.
            return frame.getClassName().startsWith("jdk.internal.reflect.")
                    || frame.getClassName().equals("java.lang.reflect.Method")
                            && frame.getMethodName().equals("invoke")
                    || frame.getMethodName().startsWith("$determino$")
                            && !frame.getMethodName().equals(SiteRewriter.INIT_BODY);
        }

        @Override
        public String method(String methodName) {
            return methodName.equals(SiteRewriter.INIT_BODY) ? "<clinit>" : methodName;
        }

        @Override
        public String name(String className) {
            return className.startsWith("determino.surrogate.")
                    ? className.substring("determino.surrogate.".length())
                    : className;
        }
    };

    void threadJoin(Ctx ctx, Thread t, long millis) throws InterruptedException {
        machine.compiler.barrier(ctx); // A call the compiler can't see into.
        machine.parking.injectInterrupt(ctx, "join");
        // ctxOf, not started: the run's first thread was never started by the program, and a join on it waits as on
        // any other (it returned at once, so a child's main.join(1000) was over while main ran on).
        Ctx target = lookForStarted(ctx, t, "join");
        if (target == null) {
            return;
        }
        if (millis != 0) {
            machine.step(ctx, Op.use("read the time", Op.TIME));
        }
        long deadline = millis == 0 ? Engine.NEVER : ctx.afterMillis(millis);
        if (!VirtualThreads.isVirtual(t) && machine.monitors.holdsLock(ctx, t)) {
            // As the JDK's join, which is this for every platform thread: the wait gives the thread's monitor up.
            while (threadIsAlive(ctx, t)) {
                long left = millis == 0 ? 0 : Math.ceilDiv(deadline - ctx.now(), 1_000_000L);
                if (millis != 0 && left <= 0) {
                    return;
                }
                machine.monitors.objWait(ctx, t, left);
            }
            return;
        }
        Thread me = currentThread(ctx);
        if (machine.virtualThreads.block(
                        ctx,
                        Time.timed(Op.use("join", "thread " + target.id()).using(startOf(ctx, t)), deadline),
                        () -> ctx.ended(target) || machine.parking.isInterrupted(me),
                        deadline,
                        null)
                && ctx.ended(target)) {
            machine.joined(ctx, target);
            return; // A pending interrupt is left alone: the JDK's join asks for one only as it waits.
        }
        machine.parking.throwIfInterrupted(ctx, null);
    }

    /** Whether {@code t} was started, and has ended: no step, for a condition of one that names it. */
    boolean hasEnded(Ctx ctx, Thread t) {
        Ctx target = ctxOf.get(t);
        return target != null && ctx.ended(target);
    }

    /** What the end of {@code t} changes, or anything if it hasn't been started. */
    Object endOf(Thread t) {
        Ctx target = ctxOf.get(t);
        return target == null ? Op.ANYTHING : "thread " + target.id();
    }

    boolean threadIsAlive(Ctx ctx, Thread t) {
        // ctxOf, not started: the run's first thread was never started by the program, and is alive all the same.
        Ctx target = lookForStarted(ctx, t, "isAlive");
        if (target == null) {
            return false;
        }
        ctx.step(Op.use("isAlive", "thread " + target.id()).using(startOf(ctx, t)));
        if (ctx.ended(target)) {
            machine.joined(ctx, target);
        }
        return !ctx.ended(target);
    }

    /** Each thread's own uncaught-exception handler; a process's default is with its {@link Groups}. */
    final Map<Thread, Thread.UncaughtExceptionHandler> handlers = new IdentityHashMap<>();

    /** From what the thread is waiting to do: BLOCKED for a monitor, WAITING or TIMED_WAITING for anything else. */
    Thread.State threadState(Ctx ctx, Thread t) {
        Ctx target = lookForStarted(ctx, t, "getState");
        if (target == null) {
            return Thread.State.NEW;
        }
        // It goes by what the thread waits for, which any step of its own or of another may have changed.
        machine.step(ctx, Op.change("getState", "thread " + target.id()).changing(Op.ANYTHING));
        if (ctx.ended(target)) {
            machine.joined(ctx, target);
        }
        return stateOf(ctx, target);
    }

    Thread.State stateOf(Ctx ctx, Ctx target) {
        if (ctx.ended(target)) {
            return Thread.State.TERMINATED;
        }
        Op blocked = target == ctx ? null : ctx.blockedOn(target);
        return blocked == null
                ? Thread.State.RUNNABLE
                : blocked.what().equals("lock")
                        ? Thread.State.BLOCKED
                        : ctx.timed(target) ? Thread.State.TIMED_WAITING : Thread.State.WAITING;
    }

    /** What the run answers about {@code t} goes by whether it has ended ({@link #threadEnded}): what such a call uses. */
    Object ends(Ctx ctx, Thread t) {
        return ctxOf.get(t) == null ? startOf(ctx, t) : endOf(t);
    }

    /** Whether {@code t} is a daemon, which another thread may say until it is started: asked, or set. */
    void daemon(Ctx ctx, Thread t, boolean change) {
        String of = "daemon status of thread " + threadId(ctx, t) + " of " + machine.world.nodes.node(ctx).name;
        if (change) {
            machine.engine().unseen(Op.change("set", of));
        } else {
            asks(ctx, t, Op.use("read", of));
        }
    }

    /**
     * The thread asks something of {@code t}: a step, as other threads change it, if it isn't of itself. Of itself (the name
     * in a line it logs) it is none, as nearly nobody else changes that; but a search is told.
     */
    void asks(Ctx ctx, Thread t, Op op) {
        if (t == currentThread(ctx)) {
            machine.engine().unseen(op);
        } else {
            machine.share(ctx, op);
        }
    }

    /** {@code t}'s name, priority or context class loader is asked for: what sets one is a step on anything. */
    void asksSetting(Ctx ctx, Thread t) {
        asks(ctx, t, SETTING);
    }

    private static final Op SETTING = Op.use("read a thread's setting", "what threads are set to");

    private final Map<Thread, Long> ids = new IdentityHashMap<>();

    /** No step tells which of two threads made one first, and so which of the two made has which number, in its name and id. */
    private static final Op NUMBERED = Op.change("number a thread", "thread numbers");

    /** The name an unnamed thread gets: Thread-0, Thread-1... counted in its process, not the host. */
    String nextName(Ctx ctx) {
        machine.engine().unseen(NUMBERED);
        return "Thread-" + groups(ctx).threadNumber++;
    }

    /**
     * A thread's id: the JVM's comes from a counter the whole host shares, so ids are handed out here, each JVM's
     * from 1 (its main thread's), in the order its threads are made, as a JVM's are. The Thread's own field is set
     * to it too, so that its {@code toString} says the same.
     */
    long threadId(Ctx ctx, Thread t) {
        Long id = ids.get(t);
        if (id == null) {
            id = reserveId(ctx);
            setId(t, id);
        }
        return id;
    }

    /** The next id, for a thread the program is to find made now, though it is made later ({@link #setId}). */
    long reserveId(Ctx ctx) {
        machine.engine().unseen(NUMBERED);
        return ++groups(ctx).lastId;
    }

    void setId(Thread t, long id) {
        ids.put(t, id);
        if (TID >= 0) {
            nz.rd.determino.internal.host.HostUnsafe.putLong(t, TID, id);
        }
    }

    @SuppressWarnings("removal")
    private static long tid() {
        try {
            return nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(Thread.class.getDeclaredField("tid"));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    /**
     * The nearest of {@code g} and its parents whose class is the program's own {@code uncaughtException}: what the
     * JDK's groups would pass an exception up to. Null if none: then the run's default handler, or print it
     * ({@link #groupHandler}), since a JDK group would hand it to the host's.
     */
    static ThreadGroup programsGroup(ThreadGroup g) {
        for (; g != null; g = g.getParent()) {
            for (Class<?> c = g.getClass(); c != ThreadGroup.class; c = c.getSuperclass()) {
                try {
                    c.getDeclaredMethod("uncaughtException", Thread.class, Throwable.class);
                    return g;
                } catch (NoSuchMethodException e) {
                    // Inherited: look further up.
                }
            }
        }
        return null;
    }

    /** What setting {@code t}'s own handler changes. */
    String handlerOf(Ctx ctx, Thread t) {
        return "handler of thread " + threadId(ctx, t) + " of " + machine.world.nodes.node(ctx).name;
    }

    /** What setting the process's default handler changes. */
    String defaultHandlerOf(Ctx ctx) {
        return "default handler of " + machine.world.nodes.node(ctx).name;
    }

    /** What a thread's group does with an exception nobody handled: the default handler's, or print it. */
    final Thread.UncaughtExceptionHandler groupHandler = (t, e) -> {
        Ctx c = Engine.current();
        Thread.UncaughtExceptionHandler ofProcess = c == null ? null : groups(c).defaultHandler;
        if (ofProcess != null) {
            ofProcess.uncaughtException(t, e);
        } else if (c != null) {
            diesOf(c, t, e);
        }
    };

    /**
     * What the JVM does with an exception that no handler of the program's took: prints it, and the thread dies. The
     * outcome keeps it ({@link Outcome#uncaught}): the run goes on, as the program would, but a test of it
     * fails. A thread whose handler the program set has had it handled.
     */
    private void diesOf(Ctx c, Thread t, Throwable e) {
        machine.nulls().explain(e);
        PrintStream err = JvmGlobals.programsErr();
        if (err != null) {
            // The program set System.err: the JVM prints there, as ThreadGroup.uncaughtException does, with the
            // stack as the program sees it.
            throwableView(e, true);
            err.print("Exception in thread \"" + t.getName() + "\" ");
            e.printStackTrace(err);
        } else {
            c.step(Op.change("print", "stdout"));
            c.emit("Exception in thread \"" + t.getName() + "\" " + e);
        }
        machine.engine().uncaught(t.getName(), e);
    }

    /** How many threads the run has started, its first included ({@code ThreadMXBean.getTotalStartedThreadCount}). */
    long startedSoFar() {
        return startedSoFar;
    }

    /** Whether {@code t} has run and ended; if so, its end is seen. */
    boolean threadEnded(Ctx ctx, Thread t) {
        Ctx target = ctxOf.get(t);
        if (target == null || target == ctx || !ctx.ended(target)) {
            return false;
        }
        machine.joined(ctx, target);
        return true;
    }

    /** The node's threads that have started and not ended, the caller's among them, oldest first. */
    List<Thread> liveThreads(Ctx ctx) {
        // Which threads are alive is what any other thread may change, starting or ending one: a step that races with
        // all.
        machine.step(ctx, Op.use("threads of " + machine.world.nodes.node(ctx).name, Op.ANYTHING));
        List<Thread> out = new ArrayList<>();
        for (Ctx t : machine.world.nodes.node(ctx).threads) {
            if (t == ctx || !ctx.ended(t)) {
                out.add(t == ctx ? currentThread(ctx) : threads.get(t.id()));
            }
        }
        return out;
    }

    /**
     * The node's live platform threads in group {@code g} (and its subgroups, if {@code recurse}), oldest first: what
     * the JDK's {@code ThreadGroup.activeCount} and {@code enumerate} count (virtual threads are in no group's count).
     */
    List<Thread> groupThreads(Ctx ctx, ThreadGroup g, boolean recurse) {
        List<Thread> out = new ArrayList<>();
        for (Thread t : liveThreads(ctx)) {
            ThreadGroup tg = t.getThreadGroup();
            if (!VirtualThreads.isVirtual(t) && tg != null && (tg == g || recurse && g.parentOf(tg))) {
                out.add(t);
            }
        }
        return out;
    }

    Thread currentThread(Ctx ctx) {
        return threads.computeIfAbsent(ctx.id(), id -> {
            // A thread the guest didn't make (the first): never started, only a name, in its JVM's "main" group.
            // Made on its own carrier, it is a daemon as that is: the run's first thread is not; a cluster node's
            // first thread is (its process lives as long as the harness keeps it), and so, by inheritance, are the
            // threads it makes, which then don't keep the run going after the node is killed or powered off.
            Thread t = new Thread(groups(ctx).main, ctx.name());
            t.setPriority(Thread.NORM_PRIORITY);
            ctxOf.put(t, ctx);
            threadId(ctx, t); // Its id, before any it makes.
            return t;
        });
    }

    /**
     * A JVM's thread groups: "system", and under it "main" (its first thread's, and so by default every thread's)
     * and "VirtualThreads" (every virtual thread's). Each node its own, as each is its own JVM.
     */
    static final class Groups {
        final ThreadGroup system;
        final ThreadGroup main;
        final ThreadGroup virtual;
        /** The last thread id it handed out. */
        long lastId;
        /** How many threads it has made without naming them: the next is {@code Thread-n}. */
        int threadNumber;
        /** {@code Thread.setDefaultUncaughtExceptionHandler}'s: the process's, never the host JVM's. */
        Thread.UncaughtExceptionHandler defaultHandler;

        Groups() {
            ThreadGroup s;
            ThreadGroup m;
            ThreadGroup v;
            try {
                MethodHandles.Lookup lookup = Rt.trustedLookup();
                MethodHandle child = lookup.findConstructor(
                        ThreadGroup.class,
                        MethodType.methodType(void.class, ThreadGroup.class, String.class, int.class, boolean.class));
                s = (ThreadGroup) lookup.findConstructor(ThreadGroup.class, MethodType.methodType(void.class))
                        .invoke();
                m = (ThreadGroup) child.invoke(s, "main", Thread.MAX_PRIORITY, false);
                v = (ThreadGroup) child.invoke(s, "VirtualThreads", Thread.MAX_PRIORITY, false);
            } catch (Throwable e) {
                // Without the JDK's own constructors: groups under the host's, which a program can tell, but no worse.
                s = new ThreadGroup("system");
                m = new ThreadGroup(s, "main");
                v = new ThreadGroup(s, "VirtualThreads");
            }
            system = s;
            main = m;
            virtual = v;
        }
    }

    private Groups groups;

    Groups groups(Ctx ctx) {
        Node n = machine.world.nodes.node(ctx);
        if (n == null) {
            if (groups == null) {
                groups = new Groups();
            }
            return groups;
        }
        Node process = n.process != null ? n.process : n;
        if (process.groups == null) {
            process.groups = new Groups();
        }
        return process.groups;
    }

    /**
     * After a Thread's constructor ran on a run's thread: the JDK's took its group (when none was given), daemon status
     * and priority from the carrier, which is the host's; they are the making thread's, as on a JVM. A virtual
     * thread is in "VirtualThreads", a daemon, of normal priority.
     */
    void threadMade(Ctx ctx, Thread t) {
        Groups gs = groups(ctx);
        Thread parent = currentThread(ctx);
        threadId(ctx, t); // Numbered when made, as the JVM numbers threads.
        if (VirtualThreads.isVirtual(t)) {
            setGroup(t, gs.virtual);
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY);
            return;
        }
        ThreadGroup g = t.getThreadGroup();
        if (g != gs.system && !gs.system.parentOf(g)) {
            g = parent.getThreadGroup(); // None given: the carrier's, which is the host's.
            setGroup(t, g);
        }
        t.setDaemon(parent.isDaemon());
        t.setPriority(Math.min(parent.getPriority(), g.getMaxPriority()));
    }

    private static final VarHandle HOLDER = holder();
    private static final long HOLDER_GROUP = holderField("group");
    private static final long HOLDER_STACK = holderField("stackSize");
    private static final long TID = tid();

    private static VarHandle holder() {
        try {
            MethodHandles.Lookup lookup = Rt.trustedLookup();
            return lookup == null
                    ? null
                    : lookup.findVarHandle(Thread.class, "holder", Class.forName("java.lang.Thread$FieldHolder"));
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    @SuppressWarnings("removal")
    private static long holderField(String name) {
        try {
            return nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(
                    Class.forName("java.lang.Thread$FieldHolder").getDeclaredField(name));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    /** The stack size given where {@code t} was made, or 0. A virtual thread has none: nor has it a holder. */
    private static long stackAskedFor(Thread t) {
        Object holder = HOLDER == null || HOLDER_STACK < 0 ? null : HOLDER.get(t);
        return holder == null ? 0 : nz.rd.determino.internal.host.HostUnsafe.getLong(holder, HOLDER_STACK);
    }

    /** Puts {@code t} in group {@code g}: the JDK's field is final, set once by the constructor (the carrier's group). */
    @SuppressWarnings("removal")
    private static void setGroup(Thread t, ThreadGroup g) {
        if (HOLDER != null && HOLDER_GROUP >= 0) {
            nz.rd.determino.internal.host.HostUnsafe.putReference(HOLDER.get(t), HOLDER_GROUP, g);
        }
    }

    public void sleep(Ctx ctx, long millis) throws InterruptedException {
        machine.compiler.barrier(ctx); // A call the compiler can't see into.
        machine.parking.throwIfSleepInterrupted(ctx, true);
        if (millis == 0) {
            // HotSpot's sleep(0) is a yield (os::naked_yield; a virtual thread's, Thread.yield): a loop of them waits.
            machine.pause(ctx, machine.nativeCall(Op.local("sleep(0)")));
            machine.wasNative(ctx);
            return;
        }
        ctx.step(Op.use("read the time", Op.TIME));
        Thread me = currentThread(ctx);
        machine.virtualThreads.block(
                ctx,
                machine.nativeCall(Op.use("wake", Op.TIME)),
                () -> machine.parking.isInterrupted(me),
                ctx.afterMillis(millis),
                null);
        machine.wasNative(ctx);
        machine.parking.throwIfSleepInterrupted(ctx, false);
    }

    /** The thread {@code t} was started as, or null if it hasn't been. */
    Ctx startedAs(Thread t) {
        return started.get(t);
    }

    /** Whether a thread of the run other than {@code ctx}, not a daemon and not ended, is one {@code of} accepts. */
    boolean anyOtherUserThread(Ctx ctx, Predicate<Ctx> of) {
        for (Map.Entry<String, Thread> e : threads.entrySet()) {
            Ctx t = ctxOf.get(e.getValue());
            if (t != null && t != ctx && !e.getValue().isDaemon() && !ctx.ended(t) && of.test(t)) {
                return true;
            }
        }
        return false;
    }

    /** {@code op}, also using each thread {@link #anyOtherUserThread} looks for: what a wait for them to end looks at. */
    Op usingOtherUserThreads(Ctx ctx, Predicate<Ctx> of, Op op) {
        for (Map.Entry<String, Thread> e : threads.entrySet()) {
            Ctx t = ctxOf.get(e.getValue());
            if (t != null && t != ctx && !e.getValue().isDaemon() && !ctx.ended(t) && of.test(t)) {
                op = op.using("thread " + t.id());
            }
        }
        return op;
    }

    /** As {@link #anyOtherUserThread}, daemons too. */
    boolean anyOtherThread(Ctx ctx, Predicate<Ctx> of) {
        for (Thread thread : threads.values()) {
            Ctx t = ctxOf.get(thread);
            if (t != null && t != ctx && !ctx.ended(t) && of.test(t)) {
                return true;
            }
        }
        return false;
    }

    private Body carrying(Body code) {
        return c -> {
            carried(c);
            try {
                code.run(c);
            } finally {
                left(c);
            }
        };
    }

    /** For the collector: what a thread that hasn't ended inherited from the one that made it, started or not. */
    void inherited(Thread t, Consumer<Object> edge) {
        Ctx of = ctxOf.get(t);
        if (INHERITABLE != null && (of == null || !endedThreads.contains(of.id()))) {
            Object locals = INHERITABLE.get(t);
            if (locals != null) {
                edge.accept(locals);
            }
        }
    }

    /** For the collector: a live thread can always reach its own Thread, and one not yet run its task; and its thread-locals. */
    void roots(Consumer<Object> root) {
        threads.forEach((id, t) -> {
            if (!endedThreads.contains(id)) {
                root.accept(t);
            }
        });
        for (Thread carrier : carriers.values()) {
            for (VarHandle of : new VarHandle[] {LOCALS, INHERITABLE}) {
                Object locals = of == null ? null : of.get(carrier);
                if (locals != null) {
                    root.accept(locals);
                }
            }
        }
    }
}
