package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.TRUSTED;
import static nz.rd.determino.internal.sandbox.Rt.ctx;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * Hooks for {@code Thread} and {@code ThreadGroup}: starting, joining, interrupting and asking about the run's threads
 * ({@link Threads}). Where the program's subclass overrides one of their methods, the {@code ...Virtual} hook runs the
 * override, as virtual dispatch would, and the {@code ...Special} hook serves its {@code super} call.
 */
public final class ThreadsRt {
    private ThreadsRt() {}

    /** {@code Thread.getStackTrace}: the program's own frames, as its JVM would show them, with none of the sandbox's. */
    public static StackTraceElement[] threadStackTrace(Thread t) {
        Ctx c = ctx();
        Threads threads = Machine.of(c).threads;
        threads.asks(c, t, Op.use("read a thread's stack", Op.ANYTHING)); // It goes by all that thread has done.
        return threads.stackTrace(c, t);
    }

    public static void threadStart(Thread t) {
        Ctx c = ctx();
        Machine.of(c).threads.threadStart(c, t);
    }

    /**
     * {@code t.start()} in the program: a subclass's own {@code start} runs, as virtual dispatch would have it (it
     * usually ends in {@code super.start()}: {@link #threadStartSpecial}); without one, the run's start.
     */
    @InsteadOf(value = "java.lang.Thread#start", in = InsteadOf.Code.ALL, subclasses = true)
    public static void threadStartVirtual(Thread t) {
        if (ownStart(t.getClass(), Thread.class) == null) {
            threadStart(t);
        } else {
            t.start(); // The program's override, rewritten: its super.start() comes back here.
        }
    }

    /** {@code super.start()} in {@code from}'s subclass: the nearest start of {@code from} and above, ending in the run's. */
    @InsteadOf(value = "java.lang.Thread#start", in = InsteadOf.Code.ALL, subclasses = true, ofSuper = true)
    public static void threadStartSpecial(Thread t, Class<?> from) throws Throwable {
        Class<?> c = ownStart(from, Thread.class.getSuperclass());
        if (c == null || c == Thread.class) {
            threadStart(t);
        } else {
            TRUSTED.findSpecial(c, "start", java.lang.invoke.MethodType.methodType(void.class), c)
                    .invoke(t);
        }
    }

    /** The class, from {@code c} up to (not including) {@code stop}, that declares {@code start()}: null if none. */
    private static Class<?> ownStart(Class<?> c, Class<?> stop) {
        for (; c != null && c != stop; c = c.getSuperclass()) {
            if (c == Thread.class) {
                return c;
            }
            if (DECLARES_START.get(c)) {
                return c;
            }
        }
        return null;
    }

    private static final ClassValue<Boolean> DECLARES_START = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals("start")
                        && m.getParameterCount() == 0
                        && !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    return true;
                }
            }
            return false;
        }
    };

    @InsteadOf(value = "java.lang.Thread#join", in = InsteadOf.Code.ALL, subclasses = true)
    public static void threadJoin(Thread t) throws InterruptedException {
        Ctx c = ctx();
        Machine.of(c).threads.threadJoin(c, t, 0);
    }

    @InsteadOf(value = "java.lang.Thread#join", in = InsteadOf.Code.ALL, subclasses = true)
    public static void threadJoin(Thread t, long millis) throws InterruptedException {
        TimeRt.timeout(millis);
        Ctx c = ctx();
        Machine.of(c).threads.threadJoin(c, t, millis);
    }

    /** {@code Thread.isVirtual()}: whether the run made it as a virtual thread ({@code Thread.ofVirtual()} and the like). */
    @InsteadOf(value = "java.lang.Thread#isVirtual", in = InsteadOf.Code.NOT_COPIES, subclasses = true)
    public static boolean threadIsVirtual(Thread t) {
        return VirtualThreads.isVirtual(t);
    }

    @InsteadOf(value = "java.lang.Thread#isAlive", in = InsteadOf.Code.ALL, subclasses = true)
    public static boolean threadIsAlive(Thread t) {
        Ctx c = ctx();
        return Machine.of(c).threads.threadIsAlive(c, t);
    }

    @InsteadOf(value = "java.lang.Thread#join", in = InsteadOf.Code.ALL, subclasses = true)
    public static void threadJoin(Thread t, long millis, int nanos) throws InterruptedException {
        threadJoin(t, TimeRt.roundedUp(millis, nanos));
    }

    /** As the JDK's: refused for a thread not started; no wait for no time; else up to {@code d}, to the millisecond above. */
    @InsteadOf(value = "java.lang.Thread#join", in = InsteadOf.Code.ALL, subclasses = true)
    public static boolean threadJoin(Thread t, java.time.Duration d) throws InterruptedException {
        if (threadGetState(t) == Thread.State.NEW) {
            throw new IllegalThreadStateException("Thread not started");
        }
        if (!threadIsAlive(t)) {
            return true;
        }
        if (d.isNegative() || d.isZero()) {
            return false;
        }
        // Past what the clock holds (292 years), 0: for ever.
        long ms = d.compareTo(java.time.Duration.ofNanos(Long.MAX_VALUE)) > 0
                ? 0
                : d.toMillis() + (d.toNanosPart() % 1_000_000 != 0 ? 1 : 0);
        threadJoin(t, ms);
        return !threadIsAlive(t);
    }

    /** As the JDK's: refused while the thread runs, and for a virtual thread, which is always one. */
    @InsteadOf(value = "java.lang.Thread#setDaemon", in = InsteadOf.Code.ALL, subclasses = true)
    public static void threadSetDaemon(Thread t, boolean on) {
        boolean virtual = VirtualThreads.isVirtual(t);
        if (virtual && !on) {
            throw new IllegalArgumentException("'false' not legal for virtual threads");
        }
        if (threadIsAlive(t)) {
            throw new IllegalThreadStateException();
        }
        if (!virtual) {
            Ctx c = ctx();
            Machine.of(c).threads.daemon(c, t, true);
            t.setDaemon(on);
        }
    }

    /** What to set, asked for {@code priority}: a virtual thread's stays as it is, and one out of range throws. */
    public static int threadPriority(Thread t, int priority) {
        return priority < Thread.MIN_PRIORITY || priority > Thread.MAX_PRIORITY || !VirtualThreads.isVirtual(t)
                ? priority
                : Thread.NORM_PRIORITY;
    }

    @InsteadOf(value = "java.lang.Thread#isDaemon", in = InsteadOf.Code.ALL, subclasses = true)
    public static boolean threadIsDaemon(Thread t) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).threads.daemon(c, t, false);
        }
        return t.isDaemon();
    }

    public static Thread.State threadGetState(Thread t) {
        Ctx c = ctx();
        return Machine.of(c).threads.threadState(c, t);
    }

    @InsteadOf(value = "java.lang.Thread#threadId", in = InsteadOf.Code.ALL, subclasses = true)
    public static long threadId(Thread t) {
        Ctx c = ctx();
        return Machine.of(c).threads.threadId(c, t);
    }

    public static void threadSetHandler(Thread t, Thread.UncaughtExceptionHandler h) {
        Ctx c = ctx();
        Threads threads = Machine.of(c).threads;
        String handler = threads.handlerOf(c, t);
        Machine.of(c).shareInOrder(c, Op.change("set an uncaught-exception handler", handler), handler);
        threads.handlers.put(t, h);
    }

    /** {@code Thread.getAllStackTraces}: the node's live platform threads, each where it is in the program's own code. */
    @InsteadOf(value = "java.lang.Thread.getAllStackTraces", in = InsteadOf.Code.ALL, subclasses = true)
    public static java.util.Map<Thread, StackTraceElement[]> threadAllStackTraces() {
        Ctx c = ctx();
        Machine m = Machine.of(c);
        java.util.Map<Thread, StackTraceElement[]> out = new java.util.LinkedHashMap<>();
        for (Thread t : m.threads.liveThreads(c)) {
            if (!VirtualThreads.isVirtual(t)) { // As the JDK's (21): platform threads only.
                out.put(t, m.threads.stackTrace(c, t));
            }
        }
        return out;
    }

    /** {@code Thread.enumerate}: as the JDK's, the current thread's group's (its subgroups' too). */
    @InsteadOf(value = "java.lang.Thread.enumerate", in = InsteadOf.Code.ALL, subclasses = true)
    public static int threadEnumerate(Thread[] into) {
        return threadGroupEnumerate(currentThreadGroup(), into, true);
    }

    public static Thread.UncaughtExceptionHandler threadGetHandler(Thread t) {
        Ctx c = ctx();
        Machine m = Machine.of(c);
        String handler = m.threads.handlerOf(c, t);
        m.shareInOrder(
                c, Op.use("read an uncaught-exception handler", handler).using(m.threads.ends(c, t)), handler);
        Thread.UncaughtExceptionHandler h = m.threads.handlers.get(t);
        // An ended thread has none, whatever was set. Without one of its own, the JDK's answer is the thread's group: it
        // passes the exception up to the default handler, or prints it (the run's: handlerUncaught).
        if (m.threads.threadEnded(c, t)) {
            return null;
        }
        return h != null ? h : t.getThreadGroup();
    }

    /**
     * {@code super.uncaughtException(t, e)} in the program's {@code ThreadGroup}: the JDK's passes it to the parent,
     * else the default handler, else prints it; the run's version of each ({@code Machine.programsGroup}).
     */
    public static void threadGroupUncaught(ThreadGroup group, Thread t, Throwable e) {
        ThreadGroup g = Threads.programsGroup(group.getParent());
        if (g != null) {
            g.uncaughtException(t, e);
        } else {
            Machine.of(ctx()).threads.groupHandler.uncaughtException(t, e);
        }
    }

    /**
     * {@code h.uncaughtException(t, e)}: a group whose class is the JDK's (no override of the program's) passes it
     * up as {@link #threadGroupUncaught}, to the run's default handler or System.err, not the host's.
     */
    @InsteadOf(
            value = {"java.lang.Thread$UncaughtExceptionHandler#uncaughtException", "java.lang.ThreadGroup#uncaughtException"},
            in = InsteadOf.Code.ALL,
            subclasses = true)
    public static void handlerUncaught(Thread.UncaughtExceptionHandler h, Thread t, Throwable e) {
        if (h instanceof ThreadGroup g && Threads.programsGroup(g) != g) {
            threadGroupUncaught(g, t, e);
        } else {
            h.uncaughtException(t, e);
        }
    }

    /** {@code g.activeCount()}: the run's live threads in it and its subgroups (a subclass's own, if it has one). */
    @InsteadOf(value = "java.lang.ThreadGroup#activeCount", in = InsteadOf.Code.ALL, subclasses = true)
    public static int threadGroupActiveCount(ThreadGroup g) {
        if (overridingGroup(g.getClass(), "activeCount", java.lang.invoke.MethodType.methodType(int.class))) {
            return g.activeCount();
        }
        Ctx c = ctx();
        return Machine.of(c).threads.groupThreads(c, g, true).size();
    }

    @InsteadOf(value = "java.lang.ThreadGroup#enumerate", in = InsteadOf.Code.ALL, subclasses = true)
    public static int threadGroupEnumerate(ThreadGroup g, Thread[] into) {
        return threadGroupEnumerate(g, into, true);
    }

    /** {@code g.enumerate(threads, recurse)}: the run's live threads in it (and its subgroups), as many as fit. */
    @InsteadOf(value = "java.lang.ThreadGroup#enumerate", in = InsteadOf.Code.ALL, subclasses = true)
    public static int threadGroupEnumerate(ThreadGroup g, Thread[] into, boolean recurse) {
        if (overridingGroup(
                g.getClass(),
                "enumerate",
                java.lang.invoke.MethodType.methodType(int.class, Thread[].class, boolean.class))) {
            return g.enumerate(into, recurse);
        }
        java.util.Objects.requireNonNull(into);
        Ctx c = ctx();
        java.util.List<Thread> live = Machine.of(c).threads.groupThreads(c, g, recurse);
        int n = Math.min(into.length, live.size());
        Machine.of(c).memory.arrayFilled(c, "ThreadGroup.enumerate", into, 0, n);
        for (int i = 0; i < n; i++) {
            into[i] = live.get(i);
        }
        return n;
    }

    /** {@code g.interrupt()}: each of the run's live threads in it and its subgroups, as {@code t.interrupt()}. */
    @InsteadOf(value = "java.lang.ThreadGroup#interrupt", in = InsteadOf.Code.ALL, subclasses = true)
    public static void threadGroupInterrupt(ThreadGroup g) {
        Ctx c = ctx();
        for (Thread t : Machine.of(c).threads.groupThreads(c, g, true)) {
            threadInterruptVirtual(t);
        }
    }

    /** Whether the program's class, from {@code c} up to (not including) ThreadGroup, overrides the method. */
    private static boolean overridingGroup(Class<?> c, String name, java.lang.invoke.MethodType type) {
        String method = name + type.toMethodDescriptorString();
        for (; c != null && c != ThreadGroup.class; c = c.getSuperclass()) {
            if (Program.loaderOf(c) instanceof Program.Loader
                    && INSTANCE_METHODS.get(c).contains(method)) {
                return true;
            }
        }
        return false;
    }

    /** {@code t.getThreadGroup()}: its group, or null once it has ended (JDK 19 and later). */
    @InsteadOf(value = "java.lang.Thread#getThreadGroup", in = InsteadOf.Code.ALL, subclasses = true)
    public static ThreadGroup threadGetGroup(Thread t) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine m = Machine.of(c);
            m.threads.asks(c, t, Op.use("read a thread's group", m.threads.ends(c, t)));
            if (m.threads.threadEnded(c, t)) {
                return null;
            }
        }
        return t.getThreadGroup();
    }

    /** The group of the thread that is running: what {@code new ThreadGroup(name)} goes under. */
    public static ThreadGroup currentThreadGroup() {
        Ctx c = Engine.current();
        return c == null
                ? Thread.currentThread().getThreadGroup()
                : Machine.of(c).threads.currentThread(c).getThreadGroup();
    }

    /** Before a thread's name, priority or context class loader is asked for ({@link JdkCalls#threadSetting}). */
    public static void threadAsked(Thread t) {
        Ctx c = Engine.current();
        if (c != null && t != null) {
            Machine.of(c).threads.asksSetting(c, t);
        }
    }

    /** After a Thread's own constructor ran in the run: what it takes from the thread that made it, the run's. */
    public static void threadMade(Thread t) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).threads.threadMade(c, t);
        }
    }

    @InsteadOf(value = "java.lang.Thread.setDefaultUncaughtExceptionHandler", in = InsteadOf.Code.ALL, subclasses = true)
    public static void setDefaultHandler(Thread.UncaughtExceptionHandler h) {
        Ctx c = ctx();
        Threads threads = Machine.of(c).threads;
        String handler = threads.defaultHandlerOf(c);
        Machine.of(c).shareInOrder(c, Op.change("set the default uncaught-exception handler", handler), handler);
        threads.groups(c).defaultHandler = h; // The process's, never the host JVM's.
    }

    @InsteadOf(value = "java.lang.Thread.getDefaultUncaughtExceptionHandler", in = InsteadOf.Code.ALL, subclasses = true)
    public static Thread.UncaughtExceptionHandler getDefaultHandler() {
        Ctx c = ctx();
        Threads threads = Machine.of(c).threads;
        String handler = threads.defaultHandlerOf(c);
        Machine.of(c).shareInOrder(c, Op.use("read the default uncaught-exception handler", handler), handler);
        return threads.groups(c).defaultHandler;
    }

    /** {@code Thread.activeCount}: as the JDK's, the current thread's group's. */
    @InsteadOf(value = "java.lang.Thread.activeCount", in = InsteadOf.Code.ALL, subclasses = true)
    public static int threadActiveCount() {
        return threadGroupActiveCount(currentThreadGroup());
    }

    public static void threadInterrupt(Thread t) {
        Ctx c = ctx();
        Machine.of(c).parking.interrupt(c, t);
    }

    /**
     * {@code t.interrupt()} in the program: a subclass's own {@code interrupt} runs, as virtual dispatch would have it
     * (one that refuses, as the JSR-166 TCK's does with a SecurityException, or one that also closes a socket); its
     * {@code super.interrupt()} comes to {@link #threadInterruptSpecial}. Without one, the run's interrupt.
     */
    @InsteadOf(value = "java.lang.Thread#interrupt", in = InsteadOf.Code.ALL, subclasses = true)
    public static void threadInterruptVirtual(Thread t) {
        if (overriding(t.getClass(), "interrupt", VOID) == null) {
            threadInterrupt(t);
        } else {
            t.interrupt(); // The program's override, rewritten.
        }
    }

    /** {@code super.interrupt()} in {@code from}'s subclass: the nearest interrupt of {@code from} and above, ending in the run's. */
    @InsteadOf(value = "java.lang.Thread#interrupt", in = InsteadOf.Code.ALL, subclasses = true, ofSuper = true)
    public static void threadInterruptSpecial(Thread t, Class<?> from) throws Throwable {
        java.lang.invoke.MethodHandle h = special(from, "interrupt", VOID);
        if (h == null) {
            threadInterrupt(t);
        } else {
            h.invoke(t);
        }
    }

    // The other overridable methods of Thread that the run answers, each as interrupt: a virtual call runs the
    // receiver's class's own override, if it has one; super.m() in an override runs the nearest above, ending in the
    // run's. (join, isAlive, threadId, getName and isVirtual are final.)

    @InsteadOf(value = "java.lang.Thread#isInterrupted", in = InsteadOf.Code.ALL, subclasses = true)
    public static boolean threadIsInterruptedVirtual(Thread t) {
        return overriding(t.getClass(), "isInterrupted", BOOLEAN) == null ? threadIsInterrupted(t) : t.isInterrupted();
    }

    @InsteadOf(value = "java.lang.Thread#isInterrupted", in = InsteadOf.Code.ALL, subclasses = true, ofSuper = true)
    public static boolean threadIsInterruptedSpecial(Thread t, Class<?> from) throws Throwable {
        java.lang.invoke.MethodHandle h = special(from, "isInterrupted", BOOLEAN);
        return h == null ? threadIsInterrupted(t) : (boolean) h.invoke(t);
    }

    @InsteadOf(value = "java.lang.Thread#getState", in = InsteadOf.Code.ALL, subclasses = true)
    public static Thread.State threadGetStateVirtual(Thread t) {
        return overriding(t.getClass(), "getState", STATE) == null ? threadGetState(t) : t.getState();
    }

    @InsteadOf(value = "java.lang.Thread#getState", in = InsteadOf.Code.ALL, subclasses = true, ofSuper = true)
    public static Thread.State threadGetStateSpecial(Thread t, Class<?> from) throws Throwable {
        java.lang.invoke.MethodHandle h = special(from, "getState", STATE);
        return h == null ? threadGetState(t) : (Thread.State) h.invoke(t);
    }

    @SuppressWarnings("deprecation")
    @InsteadOf(value = "java.lang.Thread#getId", in = InsteadOf.Code.ALL, subclasses = true)
    public static long threadGetIdVirtual(Thread t) {
        return overriding(t.getClass(), "getId", LONG) == null ? threadId(t) : t.getId();
    }

    @InsteadOf(value = "java.lang.Thread#getId", in = InsteadOf.Code.ALL, subclasses = true, ofSuper = true)
    public static long threadGetIdSpecial(Thread t, Class<?> from) throws Throwable {
        java.lang.invoke.MethodHandle h = special(from, "getId", LONG);
        return h == null ? threadId(t) : (long) h.invoke(t);
    }

    /** The program's own walks of its stack, without the sandbox's frames ({@link Walks#shown}). */
    @InsteadOf(value = "java.lang.StackWalker#walk", in = InsteadOf.Code.ALL)
    public static Object stackWalk(StackWalker walker, Function<? super Stream<StackWalker.StackFrame>, ?> function) {
        Objects.requireNonNull(function);
        return walker.walk(frames -> function.apply(Walks.shown(frames.toList()).stream()));
    }

    @InsteadOf(value = "java.lang.StackWalker#forEach", in = InsteadOf.Code.ALL)
    public static void stackForEach(StackWalker walker, Consumer<? super StackWalker.StackFrame> action) {
        Objects.requireNonNull(action);
        List<StackWalker.StackFrame> shown = walker.walk(frames -> Walks.shown(frames.toList()));
        shown.forEach(action);
    }

    @InsteadOf(value = "java.lang.StackWalker#getCallerClass", in = InsteadOf.Code.ALL)
    public static Class<?> stackCallerClass(StackWalker walker) {
        List<StackWalker.StackFrame> shown = walker.walk(frames -> Walks.shown(frames.toList()));
        try {
            shown.get(0).getDeclaringClass();
        } catch (UnsupportedOperationException notRetained) {
            return walker.getCallerClass(); // Which says so in its own words.
        }
        return Walks.caller(shown);
    }

    @InsteadOf(value = "java.lang.Thread#getStackTrace", in = InsteadOf.Code.ALL, subclasses = true)
    public static StackTraceElement[] threadStackTraceVirtual(Thread t) {
        return overriding(t.getClass(), "getStackTrace", FRAMES) == null ? threadStackTrace(t) : t.getStackTrace();
    }

    @InsteadOf(value = "java.lang.Thread#getStackTrace", in = InsteadOf.Code.ALL, subclasses = true, ofSuper = true)
    public static StackTraceElement[] threadStackTraceSpecial(Thread t, Class<?> from) throws Throwable {
        java.lang.invoke.MethodHandle h = special(from, "getStackTrace", FRAMES);
        return h == null ? threadStackTrace(t) : (StackTraceElement[]) h.invoke(t);
    }

    @InsteadOf(value = "java.lang.Thread#getUncaughtExceptionHandler", in = InsteadOf.Code.ALL, subclasses = true)
    public static Thread.UncaughtExceptionHandler threadGetHandlerVirtual(Thread t) {
        return overriding(t.getClass(), "getUncaughtExceptionHandler", GET_HANDLER) == null
                ? threadGetHandler(t)
                : t.getUncaughtExceptionHandler();
    }

    @InsteadOf(value = "java.lang.Thread#getUncaughtExceptionHandler", in = InsteadOf.Code.ALL, subclasses = true, ofSuper = true)
    public static Thread.UncaughtExceptionHandler threadGetHandlerSpecial(Thread t, Class<?> from) throws Throwable {
        java.lang.invoke.MethodHandle h = special(from, "getUncaughtExceptionHandler", GET_HANDLER);
        return h == null ? threadGetHandler(t) : (Thread.UncaughtExceptionHandler) h.invoke(t);
    }

    @InsteadOf(value = "java.lang.Thread#setUncaughtExceptionHandler", in = InsteadOf.Code.ALL, subclasses = true)
    public static void threadSetHandlerVirtual(Thread t, Thread.UncaughtExceptionHandler handler) {
        if (overriding(t.getClass(), "setUncaughtExceptionHandler", SET_HANDLER) == null) {
            threadSetHandler(t, handler);
        } else {
            t.setUncaughtExceptionHandler(handler);
        }
    }

    @InsteadOf(value = "java.lang.Thread#setUncaughtExceptionHandler", in = InsteadOf.Code.ALL, subclasses = true, ofSuper = true)
    public static void threadSetHandlerSpecial(Thread t, Thread.UncaughtExceptionHandler handler, Class<?> from)
            throws Throwable {
        java.lang.invoke.MethodHandle h = special(from, "setUncaughtExceptionHandler", SET_HANDLER);
        if (h == null) {
            threadSetHandler(t, handler);
        } else {
            h.invoke(t, handler);
        }
    }

    private static final java.lang.invoke.MethodType VOID = java.lang.invoke.MethodType.methodType(void.class);
    private static final java.lang.invoke.MethodType BOOLEAN = java.lang.invoke.MethodType.methodType(boolean.class);
    private static final java.lang.invoke.MethodType LONG = java.lang.invoke.MethodType.methodType(long.class);
    private static final java.lang.invoke.MethodType STATE = java.lang.invoke.MethodType.methodType(Thread.State.class);
    private static final java.lang.invoke.MethodType FRAMES =
            java.lang.invoke.MethodType.methodType(StackTraceElement[].class);
    private static final java.lang.invoke.MethodType GET_HANDLER =
            java.lang.invoke.MethodType.methodType(Thread.UncaughtExceptionHandler.class);
    private static final java.lang.invoke.MethodType SET_HANDLER =
            java.lang.invoke.MethodType.methodType(void.class, Thread.UncaughtExceptionHandler.class);

    /** {@code super.name()} from {@code from}'s subclass: the nearest override of {@code from} and above, or null for the run's. */
    private static java.lang.invoke.MethodHandle special(Class<?> from, String name, java.lang.invoke.MethodType type)
            throws ReflectiveOperationException {
        Class<?> c = overriding(from, name, type);
        return c == null ? null : TRUSTED.findSpecial(c, name, type, c);
    }

    /**
     * The program's class, from {@code c} up to (not including) Thread, that declares the instance method: null if
     * none. A JDK subclass's own (outside, so not rewritten) isn't counted: the run's answer stands for it, as before.
     */
    static Class<?> overriding(Class<?> c, String name, java.lang.invoke.MethodType type) {
        String method = name + type.toMethodDescriptorString();
        for (; c != null && c != Thread.class; c = c.getSuperclass()) {
            if (Program.loaderOf(c) instanceof Program.Loader
                    && INSTANCE_METHODS.get(c).contains(method)) {
                return c;
            }
        }
        return null;
    }

    /** The instance methods a class declares, as name and descriptor. */
    private static final ClassValue<java.util.Set<String>> INSTANCE_METHODS = new ClassValue<>() {
        @Override
        protected java.util.Set<String> computeValue(Class<?> c) {
            java.util.Set<String> names = new java.util.HashSet<>();
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers()) && !m.isBridge()) {
                    names.add(m.getName()
                            + java.lang.invoke.MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                                    .toMethodDescriptorString());
                }
            }
            return names;
        }
    };

    public static boolean threadIsInterrupted(Thread t) {
        Ctx c = ctx();
        return Machine.of(c).parking.isInterrupted(c, t);
    }

    @InsteadOf(value = "java.lang.Thread.interrupted", in = InsteadOf.Code.ALL, subclasses = true)
    public static boolean threadInterrupted() {
        Ctx c = ctx();
        return Machine.of(c).parking.interrupted(c);
    }

    /** The name an unnamed thread gets: Thread-0, Thread-1... counted in its process, not the host. */
    public static String nextThreadName() {
        Ctx c = ctx();
        return Machine.of(c).threads.nextName(c);
    }

    /** {@code Thread.interrupted()} in a copy's code ({@link CopyBlocking}): not a step. */
    public static boolean copyInterrupted() {
        Ctx c = ctx();
        return Machine.of(c).parking.interruptTaken(c);
    }

    /** {@code Thread.isInterrupted()} in a copy's code: not a step. */
    public static boolean copyIsInterrupted(Thread t) {
        Ctx c = ctx();
        return Machine.of(c).parking.interruptSeen(c, t);
    }

    @InsteadOf(value = "java.lang.Thread.currentThread", in = InsteadOf.Code.ALL, subclasses = true)
    public static Thread currentThread() {
        Ctx c = ctx();
        return Machine.of(c).threads.currentThread(c);
    }

    @InsteadOf(value = "java.lang.Thread.yield", in = InsteadOf.Code.ALL, subclasses = true)
    public static void yield() {
        Ctx c = ctx();
        Machine m = Machine.of(c);
        m.pause(c, m.nativeCall(Op.local("spin")));
        m.wasNative(c);
    }

    /** An instruction at most, where {@link #yield} is a native method. */
    @InsteadOf(value = "java.lang.Thread.onSpinWait", in = InsteadOf.Code.ALL, subclasses = true)
    public static void spin() {
        Ctx c = ctx();
        Machine.of(c).pause(c, Op.local("spin"));
    }
}
