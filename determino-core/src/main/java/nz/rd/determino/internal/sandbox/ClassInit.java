package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.host.HostUnsafe;

/**
 * Class initialisation as JLS 12.4.2 describes it, with each class's initialisation lock one the run can see. The
 * rewriter moves a program class's static initialiser to a method of its own, which runs here a step at a time, so
 * two threads racing to initialise a class, or deadlocking on two classes, are schedules like any other. It also
 * tracks the threads inside an initialiser the JVM runs itself, where the sandbox must not switch threads.
 */
final class ClassInit {
    private final Machine machine;

    ClassInit(Machine machine) {
        this.machine = machine;
    }

    /**
     * By thread, how many initialisers the JVM runs itself it is inside ({@link #clinit}); none listed at 0, so that
     * {@link #initialising}, asked at every read and write, finds the map empty outside them.
     */
    private final Map<String, Integer> initialising = new HashMap<>();

    /** Adds {@code delta} to {@code thread}'s count in {@link #initialising}, dropping it at 0. */
    private void initialising(String thread, int delta) {
        initialising.merge(thread, delta, (a, b) -> a + b == 0 ? null : a + b);
    }

    /**
     * Inside a static initialiser the JVM runs itself, the thread holds the JVM's own initialisation lock, which the
     * sandbox can't see: were it to give up the baton there, the next thread to need the class would block for real,
     * holding it. So nothing in such an initialiser is a place to switch, and what it writes goes straight to memory
     * (the lock publishes it). These are the JDK classes' inside and a few old interfaces'; a class of the program's has
     * its initialiser run by {@link #initialise}, step by step.
     */
    void clinit(Ctx ctx, int delta, String finished) {
        initialising(ctx.id(), delta);
        if (finished != null) {
            machine.world.nodes.node(ctx).initialised.add(finished);
        }
    }

    /** The loader and method the program's code last called itself ({@link ClassesRt#loads}), until they are entered. */
    private ClassLoader asked;

    private String askedFor;

    /** By thread, for each {@code loadClass} and {@code findClass} of the program's it is inside: whether it may switch. */
    private final Map<String, ArrayDeque<Boolean>> loading = new HashMap<>();

    void loads(ClassLoader loader, String method) {
        asked = loader;
        askedFor = method;
    }

    /**
     * A class loader of the program's own starts loading a class: the JVM asked it (at a class's first use, or as it
     * links one), or one of the JDK's loaders whose parent or superclass it is, or the program's own code. All but the
     * last hold locks of the JVM's or the JDK's, of the loader's and of the class being linked, which the sandbox can't
     * see: as in {@link #clinit}, there is no place to switch in it then.
     */
    void loadingEnter(Ctx ctx, ClassLoader loader, String method) {
        boolean switches = asked == loader && method.equals(askedFor);
        asked = null;
        loading.computeIfAbsent(ctx.id(), k -> new ArrayDeque<>()).push(switches);
        if (!switches) {
            initialising(ctx.id(), 1);
        }
    }

    void loadingExit(Ctx ctx) {
        if (!loading.get(ctx.id()).pop()) {
            initialising(ctx.id(), -1);
        }
    }

    /** How many threads {@link #initialising} lists: for tests. */
    int threadsListedInitialising() {
        return initialising.size();
    }

    /** Who is running the initialiser of the class that a step names so ({@code class a.B}), or null. */
    Ctx initialiserOf(Object target) {
        for (Init i : inits.values()) {
            if (i.by != null && target.equals("class " + i.name)) {
                return i.by;
            }
        }
        return null;
    }

    boolean initialising(Ctx ctx) {
        return !initialising.isEmpty() && initialising.getOrDefault(ctx.id(), 0) > 0;
    }

    /** A class of the program's, as JLS 12.4.2 has it: who is initialising it, and whether that is done or failed. */
    private static final class Init {
        final String name;
        final MethodHandle body;
        final Op use;
        final boolean unstepped;

        Ctx by;
        boolean done;
        Error failed;
        /** What the initialiser threw, as {@link #described}. */
        String failedWith;

        String failedIn;
        /** The threads that have seen it initialised: the class's lock is behind them (happens-before). */
        final Set<String> seen = new HashSet<>();
        /** When it finished initialising, on {@link #clock}. */
        long finishedAt;

        Init(Class<?> c) {
            Initialiser i = INITIALISER.get(c);
            name = c.getName();
            body = i.body;
            use = i.use;
            unstepped = i.unstepped;
        }
    }

    /**
     * What doesn't differ between runs of a class's initialisation.
     *
     * @param body its initialiser's body ({@link SiteRewriter#INIT_BODY}), or null if it has none of its own
     * @param use a thread's first use of it once it is done, which nothing changes again: a step of the thread's own, that
     *     no other thread's can race with. (It may be where a thread's loads can't be scheduled above. An earlier one binds
     *     them less, and a search moves the loads themselves.) So a search doesn't try what could go before it.
     * @param unstepped whether it is a JDK copy's ({@link Program#unsteppedInitialisers}): run as the JVM ran it,
     *     unstepped, unseen
     */
    record Initialiser(MethodHandle body, Op use, boolean unstepped) {}

    /** Found once a class: finding the body is a reflective lookup, and a search's runs reuse the classes. */
    static final ClassValue<Initialiser> INITIALISER = new ClassValue<>() {
        @Override
        protected Initialiser computeValue(Class<?> c) {
            MethodHandle body = initialiser(c);
            return new Initialiser(
                    body,
                    Op.local("use initialised class " + c.getName()),
                    body != null
                            && Program.loaderOf(c)
                                    .program()
                                    .unsteppedInitialisers
                                    .contains(Program.definedName(c))); // A copy's, by the name it was rewritten under.
        }
    };

    private final Map<Class<?>, Init> inits = new IdentityHashMap<>();

    /**
     * The first active use of a class of the program's ({@code new}, a static field, a static method, a
     * constructor's or static method's entry, {@code Class.forName}): JLS 12.4.2's procedure, with the class's
     * initialisation lock one the run sees. The rewriter left the JVM's own {@code <clinit>} with nothing to do and
     * moved its body to {@link SiteRewriter#INIT_BODY}, which runs here. A thread that needs a class another thread is
     * initialising waits for it (two such threads waiting on each other are a deadlock, which names the classes); the
     * thread initialising it goes on (a recursive use sees it half done); a class whose initialiser threw is
     * erroneous, and every later use is a {@code NoClassDefFoundError}.
     *
     * <p>A program class's initialiser runs a step at a time like any other code, with a step to take the class's
     * lock and one to finish. A JDK copy's ({@link Init#unstepped}) runs unstepped, as the JVM ran it before it was the run's: no
     * step of its own and no switching inside ({@link #initialising}); a thread that finds another inside one still
     * waits for it. An interface's runs so too, after one step ({@link #initialiseInterface}). Classes outside the
     * program are the JVM's own business ({@link #clinit}).
     */
    void initialise(Ctx ctx, Class<?> c) {
        Init i = inits.get(c);
        if (i == null) {
            if (c == null || Program.loaderOf(c) == null) {
                return;
            }
            i = new Init(c); // First: a class that doesn't link is none the run uses.
            used(ctx, c);
            inits.put(c, i);
        }
        if (c.isInterface()) {
            initialiseInterface(ctx, c, i);
            return;
        }
        if (i.by == ctx || i.seen.contains(ctx.id())) {
            return;
        }
        if (i.body == null) {
            initialise(ctx, c.getSuperclass()); // Step 7: its superclass first.
            initialiseInterfacesOf(ctx, c);
            i.seen.add(ctx.id());
            return;
        }
        initialise(ctx, c, i);
    }

    /** {@link #initialise(Ctx, Class)} of a class or interface with an initialiser the run calls. */
    private void initialise(Ctx ctx, Class<?> c, Init i) {
        boolean unstepped = i.unstepped;
        Init in = i;
        String target = "class " + i.name;
        boolean waits = in.by != null;
        if (!unstepped && !i.done) {
            // To take the lock. A class initialised already is only looked at, if that (compiled code has no check for one
            // initialised before it was compiled): neither a fence nor a compiler barrier.
            machine.compiler.drainStores(ctx);
        }
        // Inside an initialiser the JVM runs, or a copy's (unstepped), no switching (unless there is no choice: another
        // thread holds the class's lock). Such an initialisation takes no step of its own.
        if (waits || !unstepped && !initialising(ctx)) {
            ctx.await(
                    () -> in.done
                            ? in.use
                            : in.failed != null ? Op.use("use initialised", target) : Op.change("initialise", target),
                    () -> in.by == null,
                    Engine.NEVER);
            if (waits && !unstepped) {
                machine.compiler.loadBarrier(ctx);
            }
        }
        if (i.failed != null) {
            NoClassDefFoundError e = new NoClassDefFoundError("Could not initialize class " + i.name);
            e.initCause(new ExceptionInInitializerError(
                    "Exception " + i.failedWith + " [in thread \"" + i.failedIn + "\"]"));
            throw e;
        }
        if (i.done) {
            if (!unstepped) {
                machine.acquireUnchecked(ctx, i);
                if (i.finishedAt > startedAt.getOrDefault(ctx.id(), 0L)) {
                    // Initialised since this thread started: its code could have been compiled before, with the
                    // check, and what the initialiser wrote is read after the check, not scheduled before it (the
                    // holder idiom). Code compiled after has no check, but nor anything stale to read from before.
                    // (On the strong side: a thread's compiler barriers since its start would do as well.)
                    machine.compiler.loadBarrier(ctx);
                }
            }
            i.seen.add(ctx.id());
            return;
        }
        i.by = ctx;
        Throwable thrown = null;
        if (unstepped) {
            initialising(ctx.id(), 1);
        }
        try {
            if (!c.isInterface()) { // An interface's superinterfaces aren't initialised with it.
                initialise(ctx, c.getSuperclass());
                initialiseInterfacesOf(ctx, c);
            }
            i.body.invokeExact();
        } catch (Throwable e) {
            thrown = e;
        } finally {
            if (unstepped) {
                initialising(ctx.id(), -1);
            }
        }
        if (thrown != null
                && (machine.engine().over()
                        || thrown.getClass().getName().startsWith(Engine.class.getPackageName() + "."))) {
            throw sneaky(thrown); // The run is ending, or the thread is: not the initialiser's doing.
        }
        if (!unstepped) {
            machine.drain(ctx);
            machine.step(ctx, Op.change(thrown == null ? "finish initialising" : "fail to initialise", target));
            machine.release(ctx, i);
        }
        i.by = null;
        if (thrown == null) {
            i.done = true;
            i.finishedAt = ++clock;
            i.seen.add(ctx.id());
            machine.world.nodes.node(ctx).initialised.add(i.name);
            return;
        }
        i.failed = thrown instanceof Error e ? e : new ExceptionInInitializerError(thrown);
        i.failedWith = described(thrown);
        i.failedIn = ctx.name();
        throw i.failed;
    }

    /** As the JVM keeps it for a class's later uses: the class and the message given, whatever the program overrides. */
    private static String described(Throwable thrown) {
        Object message = MESSAGE == 0 ? null : HostUnsafe.getReference(thrown, MESSAGE);
        return thrown.getClass().getName() + (message == null ? "" : ": " + message);
    }

    /** Where a throwable holds the message it was given; 0 if this JVM doesn't let it be read. */
    static final long MESSAGE = offset("detailMessage");

    /** Where it holds its cause: itself while it has been given none. */
    static final long CAUSE = offset("cause");

    private static long offset(String field) {
        try {
            return HostUnsafe.available() ? HostUnsafe.objectFieldOffset(Throwable.class.getDeclaredField(field)) : 0;
        } catch (NoSuchFieldException e) {
            return 0;
        }
    }

    /**
     * The first uses of an interface of the program's that has a static initialiser: it runs whole, with no step inside
     * and no switching, so what it does is one step's, which may be anything. A search that prunes tries it before
     * and after the other threads' steps. Inside another initialiser that isn't stepped inside, it takes none.
     */
    private void initialiseInterface(Ctx ctx, Class<?> c, Init i) {
        if (i.body != null && (i.by == ctx || i.seen.contains(ctx.id()))) {
            return;
        }
        if (!i.done && i.by == null && i.failed == null && !initialising(ctx)) {
            if (Program.loaderOf(c).program().interfaceInitialisers.contains(i.name)) {
                machine.compiler.drainStores(ctx);
                machine.drain(ctx);
                machine.step(ctx, Op.change("initialise interface " + i.name, Op.ANYTHING));
            }
            if (i.body == null) {
                // The JVM runs it at the use ({@link #clinit}), or there is none. After the step: another thread that
                // comes meanwhile may be the one that initialises it.
                i.done = true;
            }
        }
        if (i.body != null) {
            initialise(ctx, c, i);
        }
    }

    /**
     * With a class, those of its superinterfaces that have default methods, first (JLS 12.4.2, step 7), with no step
     * of their own. (The JVM does so for a lambda's class and a proxy's too, whose interface is initialised at the
     * first use of a static of its here.)
     */
    private void initialiseInterfacesOf(Ctx ctx, Class<?> c) {
        for (Class<?> s : INITIALISED_WITH.get(c)) {
            Init i = inits.get(s);
            if (i == null) {
                used(ctx, s);
                inits.put(s, i = new Init(s));
            }
            if (i.by != ctx && !i.seen.contains(ctx.id())) {
                initialise(ctx, s, i);
            }
        }
    }

    /** The superinterfaces that are initialised with a class, by the run, in the order they are. */
    private static final ClassValue<Class<?>[]> INITIALISED_WITH = new ClassValue<>() {
        @Override
        protected Class<?>[] computeValue(Class<?> type) {
            java.util.Set<Class<?>> found = new java.util.LinkedHashSet<>();
            add(type, found);
            return found.toArray(Class<?>[]::new);
        }

        private void add(Class<?> type, java.util.Set<Class<?>> found) {
            for (Class<?> i : type.getInterfaces()) {
                if (Program.loaderOf(i) instanceof Program.Loader l) {
                    add(i, found);
                    if (hasInitialiser(i) && l.program().initialisedWithClasses.contains(Program.definedName(i))) {
                        found.add(i);
                    }
                }
            }
        }
    };

    /** A class's direct superinterfaces that are the program's: {@code getInterfaces} copies them on each call. */
    private static final ClassValue<Class<?>[]> PROGRAM_INTERFACES = new ClassValue<>() {
        @Override
        protected Class<?>[] computeValue(Class<?> type) {
            return java.util.Arrays.stream(type.getInterfaces())
                    .filter(i -> Program.loaderOf(i) != null)
                    .toArray(Class<?>[]::new);
        }
    };

    /** Ticks at each thread start and each class's initialisation finished: which came first. */
    private long clock;
    /** When each thread started, on {@link #clock}; the run's first thread isn't in it (0). */
    private final java.util.Map<String, Long> startedAt = new java.util.HashMap<>();

    /** A thread has started: classes initialised before it hold nothing its code may have read stale. */
    void started(Ctx child) {
        startedAt.put(child.id(), ++clock);
    }

    /**
     * The run's first use of a class of the program's (on a node's loader): what a new loader and a reused one see
     * alike, unlike which classes the loader has loaded, which a reused loader did in an earlier run. The class, and
     * its superinterfaces (whose default methods its instances run), are in the run's {@link Machine#loadedClasses}
     * and the node's {@code used}, in the order first used: whose stores load buffering may promise, and whose statics
     * the run's collector starts from ({@link Heap#roots}). Its superclass is used by its initialisation.
     */
    private void used(Ctx ctx, Class<?> c) {
        machine.loadedClasses.add(Program.definedName(c));
        machine.world.nodes.node(ctx).used.add(c);
        for (Class<?> s : PROGRAM_INTERFACES.get(c)) {
            if (!inits.containsKey(s)) {
                inits.put(s, new Init(s));
                used(ctx, s);
            }
        }
    }

    /** Whether {@link #initialise} has nothing (more) to do for a class: initialised, or nothing of its own to run. */
    boolean initialised(Class<?> c) {
        Init i = inits.get(c);
        return i == null ? !hasInitialiser(c) : i.done || i.body == null;
    }

    /** Whether a class has an initialiser the run calls ({@link SiteRewriter#INIT_BODY}). */
    static boolean hasInitialiser(Class<?> c) {
        return Program.loaderOf(c) instanceof Program.Loader l
                && l.program().initialisers.contains(Program.definedName(c));
    }

    /**
     * A class's {@link SiteRewriter#INIT_BODY}, or null. Found by its name alone: reflection over all of a class's
     * methods would load every class their signatures name, which the program may never have (an optional library's).
     * Finding it links the class, as its first use does on a JVM: where that fails (a class it needs isn't there), the
     * program gets the JVM's own error, and may catch it to do without the class.
     */
    private static MethodHandle initialiser(Class<?> c) {
        if (!hasInitialiser(c)) {
            return null;
        }
        try {
            return MethodHandles.privateLookupIn(c, MethodHandles.lookup())
                    .findStatic(c, SiteRewriter.INIT_BODY, MethodType.methodType(void.class));
        } catch (NoSuchMethodException e) {
            if (c.getClassLoader() instanceof Program.Loader) {
                throw new IllegalStateException(e);
            }
            return null; // It isn't rewritten: one of its name is, from another loader.
        } catch (ReflectiveOperationException e) {
            if (e.getCause() instanceof LinkageError unlinked) {
                throw unlinked;
            }
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable t) throws T {
        throw (T) t;
    }
}
