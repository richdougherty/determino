package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.run.Outcome;

/**
 * One run's machine: its configuration ({@link MachineConfig}), fixed before it is made, and the parts that do the
 * work ({@link World}, {@link Threads}, {@link Memory}, {@link CompilerLayer}, {@link Tso}, the {@link Model} and the
 * rest), each made here and holding this machine. The runtime and the harness call the part that owns the work;
 * Machine itself only coordinates them: {@link #step} passes every step through the compiler layer and memory, and
 * {@link #pause}, {@link #drain}, {@link #fence} and {@link #waitUntil} are the steps every part shares. Only ever
 * touched by the thread holding the baton; the engine knows none of it.
 */
public final class Machine {
    // ---- what the run is ----

    final Program program;
    /** Everything the machine and its parts read: fixed before it was made. */
    final MachineConfig config;

    private final Engine.Spi engine;
    /**
     * The guest classes this run has used, on any of its nodes, by binary name ({@link ClassInit#used}): those it has
     * initialised or found initialised, their superclasses and superinterfaces, and the classes it defined. What a run
     * may do with the program's classes (the constants load buffering promises) depends on this, never on what earlier
     * runs did, nor on whether its loader is new or reused.
     */
    final Set<String> loadedClasses = ConcurrentHashMap.newKeySet();
    /** What every write changes besides its location, under a model whose memory is one order; else null. */
    private final Object memoryOrder;

    // ---- the parts, each holding this machine ----

    /** The world the run's nodes live in: the nodes, the links between them, the network and the disks. */
    public final World world = new World(this);
    /** The program's threads: starting, joining, their state, ids, groups and stacks. */
    public final Threads threads = new Threads(this);
    /** What the run records: trace events, notes and snapshots. */
    public final Recorder recorder = new Recorder(this);
    /** Plain reads and writes of fields and array elements, through the model, the buffers and the compiler layer. */
    final Memory memory = new Memory(this);
    /** HotSpot's compiler layer: what C2 may reorder, hoist or promise, and where it may not. */
    final CompilerLayer compiler = new CompilerLayer(this);
    /** X86_64's store buffers: each thread's stores on their way to memory. Empty under other models. */
    final Tso tso;
    /** The model that decides what reads see (the JMM, ARM), or null under SEQUENTIAL and X86_64. */
    final Model model;
    /** The concurrent-use check of NOT_THREAD_SAFE classes, and the happens-before it follows. Off unless the program checks. */
    final ConcurrentUse uses;
    /** The program's {@code Unsafe} calls. */
    final UnsafeAccess unsafe = new UnsafeAccess(this);
    /** Accesses to primitive arrays that are not one whole element. */
    final ByteSpans spans = new ByteSpans(this);
    /** The JDK's atomics left outside, and spurious compare-and-set failures. */
    final Atomics atomics = new Atomics(this);
    /** The program's VarHandle accesses. */
    final Handles handles = new Handles(this);
    /** Calls into unseen JDK code that may synchronise. */
    final JdkSync jdkSync = new JdkSync(this);
    /** Class initialisation, and the threads inside an initialiser the JVM runs. */
    final ClassInit classInit = new ClassInit(this);
    /** The heads of the program's loops, for spin detection. */
    final Loops loops = new Loops(this);
    /** The program's monitors. */
    final Monitors monitors = new Monitors(this);
    /** Park permits and interrupts: what wakes a blocked call. */
    final Parking parking = new Parking(this);
    /** Virtual threads and their carriers; every blocking call waits through it. */
    final VirtualThreads virtualThreads = new VirtualThreads(this);
    /** The virtual clock, as the program reads it. */
    final Time time = new Time(this);
    /** The platform's management beans as the run answers them ({@link ManagementBeans}, through BeansRt). */
    final ManagementBeans beans = new ManagementBeans(this);
    /** When collections happen and what they clear; made in the constructor, once the program is known. */
    final Heap heap;
    /** The run's names for objects, and the identity hashes made from them. */
    final Names names = new Names(this);
    /** The run's seeds, and the random sources made from them. */
    final Seeds seeds = new Seeds(this);
    /** The proxies the run's values and the host's crossed seams as ({@link SeamsRt}): one each for the run. */
    final SeamsRt.Crossed crossed = new SeamsRt.Crossed();

    /** The jars of the class path the run has open as file systems ({@link FilesRt}). */
    final FilesRt.JarSystems jarSystems = new FilesRt.JarSystems();
    /** The faults the scenario injects, and the program's fault handlers. */
    final Faults faults = new Faults(this);
    /** The program's standard output. */
    final Output output = new Output(this);

    /** What a null's exception says. */
    NullText nulls() {
        return new NullText(program);
    }

    public Machine(Program program, MachineConfig config, Engine.Spi engine) {
        this.program = program;
        this.config = config;
        this.heap = new Heap(this);
        this.tso = new Tso(this, config.memory().model() == MemoryModel.X86_64);
        this.model = Model.of(this);
        this.uses = new ConcurrentUse(this, program.usesChecked);
        this.engine = engine;
        engine.attach(Machine.class, this); // For the hooks, which find it from the thread they are called on.
        if (program.sharesUnseen) {
            engine.sharesUnseen();
        }
        engine.frames(
                new Engine.Frames() { // Threads.FRAMES, and what a thread running with no step runs.
                    @Override
                    public boolean ours(StackTraceElement frame) {
                        return Threads.FRAMES.ours(frame);
                    }

                    @Override
                    public boolean hidden(StackTraceElement frame) {
                        return Threads.FRAMES.hidden(frame);
                    }

                    @Override
                    public String name(String className) {
                        return Threads.FRAMES.name(className);
                    }

                    @Override
                    public String method(String methodName) {
                        return Threads.FRAMES.method(methodName);
                    }

                    private final Waits waits = new Waits(Machine.this);

                    @Override
                    public String waitsTo(String id, Op step) {
                        return waits.to(id, step);
                    }

                    @Override
                    public boolean inTheJdk(String site) {
                        return program.sites.inTheJdk(site);
                    }

                    @Override
                    public boolean idle(String id, Op step) {
                        if (testReturned == Engine.NEVER) {
                            return false;
                        }
                        // The test's own thread waits so before it runs the hooks, and is stuck wherever else it waits.
                        return id.equals("t") ? world.nodes.awaitsRunner() : !waits.inACycle(id, step);
                    }

                    @Override
                    public long idleUntil() {
                        return testReturned == Engine.NEVER ? Engine.NEVER : testReturned + LINGERS;
                    }

                    @Override
                    public boolean goesOn() {
                        boolean first = !runnerExits && world.nodes.awaitsRunner();
                        runnerExits |= first;
                        return first;
                    }

                    @Override
                    public String running(StackTraceElement[] stack) {
                        return program.runningUnstepped(stack);
                    }
                });
        engine.outputPending(output::pending);
        engine.whenOver(world.nodes::giveBack); // Its classes, for another run, if it left nothing running.
        this.memoryOrder = model == null ? null : model.order();
        boolean loadBuffering = config.memory().on(ScopedAnomaly.LOAD_BUFFERING);
        this.promising = model != null && loadBuffering;
        if (promising) {
            engine.discardIf(model::promiseBroken); // A read of a write that was never made: not a run of the program.
        } else if (tso.on && loadBuffering) {
            engine.discardIf(compiler::promisesOpen); // The same, under X86_64 with the compiler layer.
        }
    }

    /** Whether {@link #model} may promise a read its value ({@link Promises}). */
    private final boolean promising;
    /** The step since which some promise has been open without a break; -1 while none is. */
    private long promisedSince = -1;

    /** When the program returned, if it was a method and not a {@code main}; else never. */
    private long testReturned = Engine.NEVER;

    /** How long timers go on for once the test has returned and only idle workers are left: a minute of the run's time. */
    private static final long LINGERS = 60_000_000_000L;

    /**
     * Only idle threads are left, and the test had shutdown hooks: the runner exits now, as Surefire does, and they run,
     * whatever threads the test left ({@link Nodes#naturalEnd}).
     */
    private boolean runnerExits;

    boolean runnerExits() {
        return runnerExits;
    }

    /** Whether the program was a method that a test runner would call, and has returned. */
    boolean hasTestReturned() {
        return testReturned != Engine.NEVER;
    }

    /**
     * The program was a method that a test runner would call, and it has returned. JUnit goes on then, whatever threads
     * the test left; a program whose {@code main} returned lives until they end.
     */
    public void testReturned() {
        testReturned = engine.now();
    }

    /** The machine of the run {@code ctx} is a thread of. */
    public static Machine of(Ctx ctx) {
        return ctx.engine().service(Machine.class);
    }

    // ---- coordination: every step passes through here ----

    /** A scheduling point, unless the thread is in a static initialiser: a search is told of what it does there. */
    void step(Ctx ctx, Op op) {
        compiler.beforeStep(ctx);
        memory.writing(ctx, op);
        if (promising) {
            promisesInTime();
        }
        compiler.stepping(ctx, op); // In an initialiser too: what it writes, its thread has written.
        if (initialising(ctx)) {
            engine().unseen(ordered(op));
        } else {
            ctx.step(compiler.ordered(ordered(op)));
            uses.stepped(ctx);
        }
    }

    /** Ends a run that has had a promise open for longer than one may be: it is to be discarded whatever it does. */
    private void promisesInTime() {
        if (!model.promiseBroken()) {
            promisedSince = -1;
        } else if (promisedSince < 0) {
            promisedSince = engine().steps();
        } else if (engine().steps() - promisedSince > Promises.PATIENCE) {
            engine().fail(Outcome.Kind.PRUNED, null);
        }
    }

    /**
     * Where memory is one order (ARM), a step that changes anything takes a place in it, and two such steps don't commute
     * though they touch different things: which came first can be seen later. And what a read may return there depends on how
     * long ago each write was made: every access uses the clock.
     */
    private Op ordered(Op op) {
        if (memoryOrder == null || op.isLocal()) {
            return op;
        }
        op = op.using(Op.TIME);
        return op.changesAnything() ? op.changing(memoryOrder) : op;
    }

    /** A step on something the run keeps that threads share, for a call that a static initialiser may make too. */
    void share(Ctx ctx, Op op) {
        if (initialising(ctx)) {
            engine().unseen(op);
        } else {
            step(ctx, op);
        }
    }

    /**
     * {@link #share}, for what the JDK keeps in a volatile field, or behind a lock: who finds it as another left it has seen
     * what that one did before.
     *
     * @param through what they synchronise through: one string for each thing kept
     */
    void shareInOrder(Ctx ctx, Op op, String through) {
        if (op.changesAnything()) {
            drain(ctx);
        }
        share(ctx, op);
        String sync = through.intern();
        acquire(ctx, sync);
        if (op.changesAnything()) {
            release(ctx, sync);
        }
    }

    /** {@code op}, an access's step or a monitor's, also changing the order of full barriers if the model takes one in it. */
    Op barriers(Op op, Model.Accessing what, Jmm.Mode mode) {
        Object order = model == null ? null : model.barrierOrder(what, mode);
        return order == null ? op : op.changing(order);
    }

    /**
     * After a native method of the JVM's: HotSpot's wrapper round one has a full barrier on the way back, on every processor
     * ({@code DMB ISH}, {@code sync}), whatever the method did. By the JMM's letter it orders nothing.
     */
    void wasNative(Ctx ctx) {
        if (model != null && model.parkingSynchronises() && !initialising(ctx)) {
            model.fence(ctx, Model.Fence.FULL);
        }
    }

    /** {@code op}, with the barrier of {@link #wasNative} in the same step. */
    Op nativeCall(Op op) {
        return barriers(op, Model.Accessing.READ_MODIFY_WRITE, Jmm.Mode.VOLATILE);
    }

    /** A spin hint or a yield: a step after which the thread stands aside until someone else has stepped. */
    void pause(Ctx ctx, Op op) {
        if (model != null) {
            model.compilerBarrier(ctx); // A call the compiler can't see into: what the loop reads is read again.
        }
        compiler.barrier(ctx);
        if (!initialising(ctx)) {
            ctx.pause(op);
        }
        compiler.loadBarrier(ctx); // The loads after it run after it.
    }

    /** Waits for this thread's stores to reach memory ({@link Tso#drain}): for {@code Scenario}, at the program's end. */
    public void drain(Ctx ctx) {
        tso.drain(ctx);
    }

    /**
     * After a store in {@code mode}: under X86_64 the thread waits for its buffer where the JVM's x86 mapping puts a
     * store-load barrier after it ({@link Mapping#HOTSPOT_X86_64}: a volatile store's {@code lock addl}).
     */
    void afterStore(Ctx ctx, Jmm.Mode mode) {
        if (tso.mapping.store(mode).after().storeLoad) {
            drain(ctx);
        }
    }

    /**
     * Before a read-modify-write in {@code mode} (a compare-and-set, an exchange, a get-and-update): under X86_64 a
     * locked instruction, which waits for the thread's buffer ({@link Mapping#HOTSPOT_X86_64}).
     */
    void beforeReadModifyWrite(Ctx ctx, Jmm.Mode mode) {
        Mapping.Rmw rmw = tso.mapping.rmw(mode);
        if (rmw.before().storeLoad || rmw.after().storeLoad) {
            drain(ctx);
        }
    }

    /** What a fence changes that orders only its own thread's accesses: its place among the fences, for the concurrent-use check. */
    private static final Object FENCE_ORDER = new Op.Ordering("the order of fences");

    /**
     * Whether a fence orders only its own thread's accesses, so that it makes no difference when it comes among the
     * other threads' steps: every fence where memory is sequential, and one that only releases, unless the model makes it
     * more ({@link Model#fenceReachesOthers}). An acquiring one may decide which writes another thread can still place before
     * what this one read; and under X86_64 with the compiler layer a fence says which buffered stores may pass others, and
     * how old a write a later load may still return.
     */
    private boolean ordersOnlyItsThread(Model.Fence fence) {
        if (tso.on && (compiler.compiled() || compiler.loadScheduling())) {
            return false;
        }
        if (model != null && model.fenceReachesOthers(fence)) {
            return false;
        }
        return model == null && !tso.on || fence == Model.Fence.RELEASE || fence == Model.Fence.STORE_STORE;
    }

    /**
     * A fence ({@code VarHandle}'s static ones, {@code Unsafe}'s): a step that conflicts with everything, unless it
     * orders only its own thread's accesses ({@link #ordersOnlyItsThread}). Under X86_64 a full fence waits for the thread's buffer (the others order nothing x86 doesn't); a model has it by kind.
     */
    void fence(Ctx ctx, String which) {
        compiler.barrier(ctx);
        Model.Fence fence = Model.Fence.named(which);
        if (tso.mapping.fence(fence).storeLoad) {
            drain(ctx); // x86: fullFence's lock addl; the others emit nothing.
        }
        step(ctx, Op.change(which, ordersOnlyItsThread(fence) ? FENCE_ORDER : Op.ANYTHING));
        fenced(ctx);
        if (model != null && !initialising(ctx)) {
            model.fence(ctx, fence);
        }
        uses.fence(ctx, fence != Model.Fence.RELEASE, fence != Model.Fence.ACQUIRE);
    }

    /** Whether the thread is inside a static initialiser the JVM runs, where nothing is a place to switch. */
    boolean initialising(Ctx ctx) {
        return classInit.initialising(ctx);
    }

    /**
     * After a fence's step. It orders its own thread's accesses, and a full one passes on what the thread has seen, which a
     * loop that only looks has nothing new of: nobody waits for that, and it looks at nothing, so that a loop with a fence in it
     * ({@code while (!ready) VarHandle.acquireFence();}) is seen to wait. The step still conflicts with everything.
     */
    void fenced(Ctx ctx) {
        if (!initialising(ctx)) {
            ctx.onlyOrdered();
        }
    }

    /** After a compare-and-set's step: one that failed changed nothing, which is what a loop around it wants to know. */
    boolean tried(Ctx ctx, boolean done) {
        if (!done && !initialising(ctx)) {
            ctx.unchanged();
        }
        return done;
    }

    Object tried(Ctx ctx, Object result) {
        if (result == Boolean.FALSE || Boolean.FALSE.equals(result)) {
            tried(ctx, false);
        }
        return result;
    }

    /** Synchronises through {@code sync} under a model that decides reads (see {@code Net.sync}), and as {@link #learned}. */
    void networkSync(Ctx ctx, Object sync) {
        learned(ctx);
        if (model != null && !initialising(ctx)) {
            model.acquire(ctx, sync);
            model.release(ctx, sync);
        }
        uses.acquire(ctx, sync);
        uses.release(ctx, sync);
    }

    /**
     * Whether a call into the operating system orders the thread's memory with that of a thread that sees what it did
     * there. On a processor it does: the kernel locks what it changes, and the compiler can't see into the call. Java's
     * own model promises nothing, so under it, and for the concurrent-use check, such a hand-over is still a race.
     */
    boolean systemCallsOrder(Ctx ctx) {
        return (tso.on || model != null && config.memory().model() != MemoryModel.JMM) && !initialising(ctx);
    }

    /** What others did before {@code change} was last {@link #showing shown} is seen from now on. */
    void seeing(Ctx ctx, Object change) {
        if (model != null) {
            model.acquire(ctx, change);
        }
    }

    /** What the thread has done is seen by whoever sees {@code change}. Under X86_64 its stores are in memory by then: {@link #drain} first. */
    void showing(Ctx ctx, Object change) {
        if (model != null) {
            model.release(ctx, change);
        }
    }

    /** The compiler moves nothing across a call it can't see into, nor does the processor: one is made by a native method. */
    void systemCall(Ctx ctx) {
        learned(ctx);
        wasNative(ctx);
    }

    // ---- happens-before: the model's, and the concurrent-use check's ----

    /**
     * The thread has learned what another did: by a volatile read, a lock or a call the compiler can't see into, and it moves
     * no later load above any of those, nor keeps a register copy across it. The clocks don't say so to the compiler's layer.
     */
    private void learned(Ctx ctx) {
        compiler.barrier(ctx);
    }

    /** Acquires {@code sync} (a monitor, an interrupt status), and as {@link #learned}. */
    void acquire(Ctx ctx, Object sync) {
        learned(ctx);
        acquireUnchecked(ctx, sync);
    }

    /**
     * Acquires {@code sync}, where compiled code may have nothing that keeps a later load after it: a class initialised
     * before the code was compiled, which it doesn't check.
     */
    void acquireUnchecked(Ctx ctx, Object sync) {
        if (model != null) {
            model.acquire(ctx, sync);
        }
        uses.acquire(ctx, sync);
    }

    /** Acquires the monitor {@code m}, just entered: {@code nested} if the thread held it already. */
    void entered(Ctx ctx, Object m, boolean nested) {
        acquire(ctx, m);
        if (model != null && !nested) {
            model.monitorEntered(ctx);
        }
    }

    /** Releases the monitor {@code m}, being left for good or by a wait. */
    void left(Ctx ctx, Object m) {
        release(ctx, m);
        if (model != null) {
            model.monitorLeft(ctx);
        }
    }

    /** Releases {@code sync}: what this thread has done happens before whatever acquires it next. */
    void release(Ctx ctx, Object sync) {
        if (model != null) {
            model.release(ctx, sync);
        }
        uses.release(ctx, sync);
    }

    /** {@code Thread.start}: everything the parent has done happens before the child. */
    void started(Ctx parent, Ctx child) {
        classInit.started(child);
        if (model != null) {
            model.started(parent, child);
        }
        wasNative(parent);
        uses.started(parent, child);
    }

    /** A join that returned, an {@code isAlive} that said no, or anything else that shows it: the thread's end is seen. */
    void joined(Ctx joiner, Ctx ended) {
        learned(joiner);
        if (model != null) {
            model.joined(joiner, ended);
        }
        uses.joined(joiner, ended);
    }

    /** While a {@link #waitUntil} condition is being evaluated: the locations it has read. */
    private List<Object> watched;

    /** A handle read {@code field} of {@code o} (a class, for a static). */
    public void looked(Object o, Class<?> declaring, String field) {
        if (watched != null) {
            String object = o instanceof Class<?> ? null : names.nameIfAny(o);
            String simple = declaring.getName().substring(declaring.getName().lastIndexOf('.') + 1);
            // An object no step has touched has no name yet, and looking mustn't be what names it: whatever touches
            // it first could be what the condition waits for.
            watch(o instanceof Class<?> ? simple + "." + field : object == null ? Op.ANYTHING : object + "." + field);
        }
    }

    /** A handle read element {@code index} of {@code array}. */
    public void lookedAt(Object array, int index) {
        if (watched != null) {
            String object = names.nameIfAny(array);
            watch(object == null ? Op.ANYTHING : object + "[" + index + "]");
        }
    }

    /** A handle found something not there to read (a node that has died, a class not yet initialised). */
    public void lookedInVain() {
        watch(Op.ANYTHING);
    }

    private void watch(Object target) {
        if (watched != null && !watched.contains(target)) {
            watched.add(target);
        }
    }

    /**
     * Blocks until {@code condition} holds, or {@code timeoutMillis} pass (0: never): a guard, evaluated by the
     * engine, not code that polls. The wait's op uses exactly the locations the condition last read through its
     * handles, so a step that could change its answer conflicts with it and no other does: a search needn't
     * treat everything that happens meanwhile as racing with the wait. A condition that throws doesn't hold yet.
     */
    public boolean waitUntil(Ctx ctx, String what, BooleanSupplier condition, long timeoutMillis) {
        long deadline = Engine.NEVER;
        if (timeoutMillis > 0) {
            step(ctx, Op.use("read the time", Op.TIME));
            deadline = ctx.afterMillis(timeoutMillis);
        }
        boolean timed = deadline != Engine.NEVER;
        Op[] op = {Op.use(what, Op.ANYTHING)};
        return ctx.await(
                () -> op[0],
                () -> {
                    List<Object> outer = watched;
                    watched = new ArrayList<>();
                    boolean holds = false;
                    try {
                        holds = condition.getAsBoolean();
                    } catch (RuntimeException e) {
                        watch(Op.ANYTHING);
                    } finally {
                        Op read = Op.useAll(what, watched);
                        op[0] = timed ? read.using(Op.TIME) : read;
                        watched = outer;
                    }
                    return holds;
                },
                deadline);
    }

    // ---- the rest ----

    /** The program's site {@code id}: an access, call or method the rewriter numbered. */
    Sites.Site site(int id) {
        return program.sites.get(id);
    }

    /** The engine running the run, as the sandbox sees it. */
    Engine.Spi engine() {
        return engine;
    }

    /** Ends the run: the program reached something the sandbox can't control. Never returns. */
    void unsupported(Ctx ctx, String what) {
        engine.fail(Outcome.Kind.UNSUPPORTED, what + " (reached on thread \"" + ctx.name() + "\")");
    }

    /**
     * Guest code ran on a thread the run didn't start: the run ends, saying where. Called on that thread. Which of a
     * pool's threads it was is the host's chance, so the numbers in its name are left out ({@code pool-N-thread-N}):
     * runs that end this way for one reason have one outcome.
     */
    void escaped(Thread thread, String where) {
        engine.endFromOutside(
                Outcome.Kind.LOST_CONTROL,
                "guest code ran on thread \"" + thread.getName().replaceAll("-\\d+", "-N")
                        + "\", which the run didn't start, in " + where
                        + " (a JDK class that runs tasks on threads of its own, left outside: bring it inside)");
    }
}
