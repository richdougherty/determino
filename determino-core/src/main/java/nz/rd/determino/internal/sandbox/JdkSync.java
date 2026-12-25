package nz.rd.determino.internal.sandbox;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * Calls into JDK code left unseen that may synchronise ({@code Treatment.callSynchronises}): each a step that may
 * touch anything and a full fence, and under a model an acquire and release of one object all such calls share. A
 * lock-free read ({@link #LOCK_FREE_READS}) is an acquire only. With {@code strictJdk}, a call into a JDK class not
 * reviewed for the memory model ({@code JdkTable.reviewed}) ends the run.
 */
final class JdkSync {
    /**
     * The JDK's methods that only read, with no lock and no compare-and-set, on an object of exactly that class: on a
     * real JVM an acquire load at most ({@code ConcurrentHashMap.get} is {@code tabAt}, an acquire, and a volatile read
     * of the value: a plain {@code mov} on x86, {@code ldar} on ARM64), which orders nothing before it. So such a call
     * doesn't drain the thread's stores, isn't a fence, and publishes nothing: it acquires what the calls before it
     * published, which a get that finds a put's key needs. Every other call keeps the full fence: a write's CAS or
     * lock is a locked instruction on x86, and reads of other classes may CAS (a skip list or a linked queue helps
     * unlink nodes). Left out: a get on a treeified bin takes its read lock with a CAS, which this doesn't see.
     */
    static final java.util.Map<String, java.util.Set<String>> LOCK_FREE_READS = java.util.Map.of(
            "java.util.concurrent.ConcurrentHashMap",
                    java.util.Set.of("get", "getOrDefault", "containsKey", "isEmpty", "size", "mappingCount"),
            "java.util.concurrent.CopyOnWriteArrayList", java.util.Set.of("get", "size", "isEmpty", "contains"),
            "java.util.concurrent.CopyOnWriteArraySet", java.util.Set.of("size", "isEmpty", "contains"));

    /**
     * Methods, of any class of {@code java.util.concurrent}'s, that have changed nothing where they give null or false: a loop
     * round one waits for another thread ({@code while (!lock.tryLock()) {}}, {@code while (queue.poll() == null) {}}).
     */
    private static final java.util.Set<String> TRIES =
            java.util.Set.of("tryLock", "tryAcquire", "tryReadLock", "tryWriteLock", "poll", "pollFirst", "pollLast");

    /** Such methods that change nothing, whatever they give. */
    private static final java.util.Set<String> LOOKS = java.util.Set.of(
            "get",
            "getOrDefault",
            "getState",
            "containsKey",
            "contains",
            "isEmpty",
            "size",
            "mappingCount",
            "peek",
            "peekFirst",
            "peekLast",
            "isLocked",
            "isWriteLocked",
            "isReadLocked",
            "isDone",
            "isCancelled",
            "isCompletedExceptionally",
            "getCount",
            "availablePermits",
            "sum",
            "isShutdown",
            "isTerminated");

    /** Whether what a call gives may tell that it changed nothing ({@link #gave}). */
    static boolean mayOnlyLook(String method, String desc) {
        return LOOKS.contains(method) && !desc.endsWith("V")
                || TRIES.contains(method) && (desc.endsWith("Z") || desc.endsWith(";"));
    }

    /** The step of the last {@link #call}, and whose. */
    private Ctx called;

    private long calledAt;

    /**
     * {@link #call} has returned, and gave {@code result}: if no step has come since, its own or another thread's, that was all
     * it did, and a loop round one that changed nothing is seen to wait.
     */
    void gave(Ctx ctx, String method, Object result) {
        if (called == ctx
                && calledAt == machine.engine().steps()
                && !machine.initialising(ctx)
                && (LOOKS.contains(method) || result == null || Boolean.FALSE.equals(result))) {
            ctx.unchanged();
        }
        called = null;
    }

    /** What calls into unseen JDK code that may synchronise synchronise through, under a model. */
    private static final Object UNSEEN_JDK = "unseen JDK code";

    private final Machine machine;

    JdkSync(Machine machine) {
        this.machine = machine;
    }

    /** Whether a class (binary name) is the program's own: a class not stepped inside, which no JDK table reviews. */
    private static boolean programClass(String className) {
        return !className.startsWith(Program.SURROGATE_BINARY) && ClassFacts.isGuest(className.replace('.', '/'));
    }

    /**
     * A call into JDK code that may synchronise, unseen: the thread's stores go first, one step that may touch
     * anything, a full fence, and an acquire and release of one object all such calls share.
     */
    void call(Ctx ctx, int siteId) {
        String owner = machine.site(siteId).owner();
        call(ctx, siteId, owner, owner);
    }

    /** {@link #call(Ctx, int)}, for a call on an object of {@code className}, whose code is {@code jdkClass}'s. */
    void call(Ctx ctx, int siteId, String jdkClass, String className) {
        Site s = machine.site(siteId);
        if (machine.config.memory().strictJdk()
                && !programClass(jdkClass)
                && !machine.program.jdk().reviewed(jdkClass)) {
            machine.unsupported(
                    ctx,
                    "a call to " + className + "." + s.name() + " at " + s.where() + ": a JDK class not reviewed"
                            + " for the memory model (strictJdk; without it, the call is a full fence)");
        }
        boolean read = lockFreeRead(s.name(), jdkClass, className);
        if (!read) {
            machine.drain(ctx);
        }
        machine.step(
                ctx,
                Op.change(s.owner().substring(s.owner().lastIndexOf('.') + 1) + "." + s.name(), Op.ANYTHING)
                        .at(s.where()));
        after(ctx, read);
        if (jdkClass.startsWith("java.util.concurrent.")) {
            called = ctx;
            calledAt = machine.engine().steps();
        }
    }

    /** The JDK's code reads an object that threads share, given to it ({@link JdkCallsRt#jdkReads}): an acquire, no more. */
    void reads(Ctx ctx, int siteId) {
        Site s = machine.site(siteId);
        machine.step(
                ctx,
                looking(s.owner().substring(s.owner().lastIndexOf('.') + 1) + "." + s.name(), Op.ANYTHING)
                        .at(s.where()));
        looked = ctx;
        lookedAt = machine.engine().steps();
        looked(ctx);
        resumed(ctx);
    }

    /**
     * A collection's code, unseen, goes on after it ran the program's ({@link JdkCalls#programRan}), and may now put what
     * that made where other threads find it, so all the program's code did is published. If that code took steps, others may
     * have been in the collection meanwhile, so this is one; the run had taken {@code before} when it was called.
     */
    void goesOn(Ctx ctx, int siteId, long before) {
        if (machine.initialising(ctx)) {
            return; // Part of the start's one step.
        }
        if (machine.engine().steps() != before) {
            Site s = machine.site(siteId);
            machine.drain(ctx);
            machine.step(
                    ctx,
                    Op.change(s.owner().substring(s.owner().lastIndexOf('.') + 1) + "." + s.name(), Op.ANYTHING)
                            .at(s.where()));
        }
        after(ctx, false);
    }

    /**
     * As {@link #goesOn}, for a library's code, once the program's has taken steps: unless this thread's library code went on,
     * or waited, at the last of them.
     */
    void libraryGoesOn(Ctx ctx, int siteId, long before) {
        if (!(wentOn == ctx && wentOnAt == machine.engine().steps())) {
            goesOn(ctx, siteId, before);
            wentOn(ctx);
        }
    }

    private void wentOn(Ctx ctx) {
        wentOn = ctx;
        wentOnAt = machine.engine().steps();
    }

    private Ctx wentOn;

    private long wentOnAt;

    /**
     * The JDK's code, unseen, has returned, and may have run the program's and kept what that made: all of it is published. No
     * step: no other thread has run since the program's code took its last.
     */
    void returned(Ctx ctx) {
        if (!machine.initialising(ctx)) {
            machine.engine().unseen(Op.change("keep a value", Op.ANYTHING));
            after(ctx, false);
        }
    }

    /** The thread that last looked at a collection, or called into its code, and how many steps there had been then. */
    private Ctx looked;

    private long lookedAt;

    /**
     * A collection's code, unseen, looks at it again: for the next element, after the program's action on the last, or as a
     * stream that was made earlier starts ({@link JdkCalls#traversalStarts}). {@code again} if the thread may just have had
     * such a look, with nothing since: then it is the same one.
     */
    void looks(Ctx ctx, int siteId, boolean again) {
        if (machine.initialising(ctx)
                || again && looked == ctx && lookedAt == machine.engine().steps()) {
            return;
        }
        reads(ctx, siteId);
        machine.compiler.barrier(ctx);
    }

    private void looked(Ctx ctx) {
        if (machine.model != null && !machine.initialising(ctx)) {
            machine.model.looked(ctx, UNSEEN_JDK);
        }
    }

    /** A step that looks at what the JDK's code keeps, with a volatile load: with the barriers the model has round one. */
    private Op looking(String what, Object target) {
        return machine.barriers(Op.use(what, target), Model.Accessing.LOAD, Jmm.Mode.VOLATILE);
    }

    /** What a call that may synchronise orders, once its step is taken. */
    private void after(Ctx ctx, boolean read) {
        looked = ctx;
        lookedAt = machine.engine().steps();
        machine.compiler.barrier(ctx);
        if (read) {
            // A volatile load, no more: it sees what the calls before it published, and publishes nothing.
            looked(ctx);
            resumed(ctx);
            return;
        }
        if (machine.model != null && !machine.initialising(ctx)) {
            machine.model.changed(ctx, UNSEEN_JDK);
            machine.model.fence(ctx, Model.Fence.FULL);
            // The JDK code may publish to another thread through its own state, which is unseen (a map's put and
            // get): every such call synchronises with every other, as if through one lock. A fence alone orders
            // only the caller's accesses (ARM's DMB), which would let a thread meeting another there read stale.
            machine.model.acquire(ctx, UNSEEN_JDK);
            machine.model.release(ctx, UNSEEN_JDK);
        }
        machine.uses.acquire(ctx, UNSEEN_JDK);
        machine.uses.release(ctx, UNSEEN_JDK);
    }

    /** What the copies' calls touch: only another call can race with one, as the copies keep what they call to themselves. */
    private static final Op.Unsaid COPIES_SHARE = new Op.Unsaid("what the JDK's classes share");

    /** Whether a copy stepped inside has called one that isn't, in this run. */
    private boolean copiesMet;

    /**
     * What a park touches: also what the copies share, where they meet. The thread may be in such a call, a lock's or a
     * condition's, and once woken takes the lock again with no step but this one.
     */
    Op park(Op op) {
        return copiesMet ? op.changing(COPIES_SHARE) : op;
    }

    /** A call by a copy that is stepped inside ({@link JdkCalls#copysCall}). In a start that is one step, it is part of it. */
    void copysCall(Ctx ctx, int siteId) {
        if (machine.initialising(ctx)) {
            return;
        }
        copiesMet = true;
        Site s = machine.site(siteId);
        String what = s.owner().substring(s.owner().lastIndexOf('.') + 1) + "." + s.name();
        boolean read = lockFreeRead(s.name(), s.owner(), s.owner());
        if (!read) {
            machine.drain(ctx);
        }
        machine.step(ctx, (read ? looking(what, COPIES_SHARE) : Op.change(what, COPIES_SHARE)).at(s.where()));
        if (LOOKS.contains(s.name())) {
            ctx.unchanged();
        }
        after(ctx, read);
    }

    /** Whether a call of {@code method} on an object of {@code className}, whose code is {@code jdkClass}'s, only reads. */
    static boolean lockFreeRead(String method, String jdkClass, String className) {
        java.util.Set<String> reads = LOCK_FREE_READS.get(jdkClass);
        return reads != null
                && reads.contains(method)
                && (className.equals(jdkClass) || className.equals(Program.SURROGATE_BINARY + jdkClass));
    }

    /**
     * A call into a copy that waited inside (a park: {@code LinkedBlockingQueue.take} on an empty queue) goes on: it
     * was woken through the copy's own state, unseen, so it acquires what every such call has published, as if it
     * were called again. Not a step: waiting was.
     */
    void resumed(Ctx ctx) {
        wentOn(ctx);
        if (machine.model != null && !machine.initialising(ctx)) {
            machine.model.acquire(ctx, UNSEEN_JDK);
        }
        machine.uses.acquire(ctx, UNSEEN_JDK);
    }
}
