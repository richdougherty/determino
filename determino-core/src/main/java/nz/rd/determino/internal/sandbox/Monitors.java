package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * The program's monitors: {@code synchronized}, {@code Object.wait} and {@code notify}, as the run sees them. Each
 * monitor has an owner, a count and a wait set, and entering, leaving and waking are steps the schedule orders, with
 * an acquire and a release under a memory model. With the compiler layer, a lock on an object that never escapes may
 * be elided, and two blocks in a row on one object may be coarsened into one.
 */
final class Monitors {
    private final Machine machine;

    Monitors(Machine machine) {
        this.machine = machine;
    }

    private static final class Monitor {
        Ctx owner;
        int count;
        /** What {@link Ctx#tookLock} gave when its owner took it. */
        long took;

        final List<Ctx> waiting = new ArrayList<>();
        /** The one thread that has ever taken it, by {@link #hostEnter} only: its enters and exits take no step. */
        Ctx biased;
        /** Whether a thread has waited to enter it or on it: HotSpot has made it an {@code ObjectMonitor}, and leaves it so. */
        boolean inflated;
        /** The monitor of a platform {@code Thread}: whether that had ended when the monitor's owner took it. */
        boolean tookEnded;

        /** Whether {@code ctx} holds it; not if its leaving is still in its store buffer ({@link Tso#unlocked}), though nobody else can enter yet. */
        boolean heldBy(Ctx ctx) {
            return owner == ctx && count > 0;
        }
    }

    private final WeakIdentityMap<Monitor> monitors = new WeakIdentityMap<>();

    /** How many objects the run has made a monitor for, whether or not the host's collector has taken them since. For tests. */
    int made;

    private Monitor made() {
        made++;
        return new Monitor();
    }

    /** The objects the run has a monitor for that are still there. For tests. */
    java.util.List<Object> objects() {
        return monitors.keys();
    }

    /** Who has the monitor of the object of that name ({@link Names}), or null: for a deadlock's report. */
    Ctx ownerOf(Object name) {
        for (Object o : monitors.keys()) {
            if (name.equals(machine.names.nameIfAny(o))) {
                return monitors.get(o).owner;
            }
        }
        return null;
    }

    void monitorEnter(Ctx ctx, Object o) {
        if (o == null) {
            throw machine.nulls().monitor();
        }
        if (machine.initialising(ctx)) {
            Monitor free = monitors.computeIfAbsent(o, this::made);
            if (free.owner == null || free.owner == ctx) {
                jdkEnter(ctx, o); // No place to switch, as nothing is there (ClassInit.clinit).
                return;
            }
        }
        machine.drain(ctx);
        Monitor m = monitors.computeIfAbsent(o, this::made);
        if (m.biased != ctx) {
            m.biased = null;
        }
        if (m.owner != null && m.owner != ctx && !m.inflated) {
            m.inflated = true;
            unseen(o);
        }
        machine.virtualThreads.block(
                ctx,
                taking(
                        o,
                        machine.barriers(Op.change("lock", machine.names.name(ctx, o)), Model.Accessing.MONITOR, null)),
                () -> m.owner == null || m.owner == ctx,
                Engine.NEVER,
                machine.config.jvm().monitorsPin());
        if (m.count == 0) {
            took(ctx, m);
            m.tookEnded = tookEnded(ctx, o);
        } else {
            nested(ctx); // It had it already.
        }
        m.owner = ctx;
        m.count++;
        machine.compiler.barrier(ctx);
        machine.entered(ctx, m, m.count > 1);
    }

    // A platform thread that ends wakes all who wait on its Thread (Thread.join is such a wait). It ends under that
    // monitor, so not while another thread has it: what counts is whether it had ended when the monitor was taken. Here
    // it may end meanwhile; the wait then finds that it has.

    /** {@code o} if it is a platform thread, or null. */
    private static Thread asThread(Object o) {
        return o instanceof Thread t && !VirtualThreads.isVirtual(t) ? t : null;
    }

    private Op taking(Object o, Op lock) {
        Thread t = asThread(o);
        return t == null ? lock : lock.using(machine.threads.endOf(t));
    }

    private boolean tookEnded(Ctx ctx, Object o) {
        Thread t = asThread(o);
        return t != null && machine.threads.hasEnded(ctx, t);
    }

    // For a loop that waits (Ctx.loop), after a monitor's step. A start that is one step (ClassInit) takes none here:
    // what
    // the thread did last is then a step of its own from before, which these are not about.

    private void took(Ctx ctx, Monitor m) {
        if (!machine.initialising(ctx)) {
            m.took = ctx.tookLock();
        }
    }

    private void letGo(Ctx ctx, Monitor m) {
        if (!machine.initialising(ctx)) {
            ctx.letLockGo(m.took);
        }
    }

    private void nested(Ctx ctx) {
        machine.fenced(ctx);
    }

    void monitorExit(Ctx ctx, Object o) {
        if (machine.engine().over()) {
            // Unwinding at the end of the run. javac's handler for a synchronized block covers itself: an exit that
            // threw here would be caught by the handler that made it, for ever.
            return;
        }
        Monitor m = owned(ctx, o, null);
        if (m.count == 1 && m.inflated && machine.tso.on && !machine.initialising(ctx)) {
            String name = machine.names.name(ctx, o);
            machine.step(ctx, machine.tso.stored(ctx, Op.change("unlock", name)));
            letGo(ctx, m);
            machine.left(ctx, m);
            m.count = 0;
            machine.tso.unlocked(ctx, o, name, () -> m.owner = null);
            return;
        }
        if (m.count == 1) { // Still held, a nested block's end is no barrier: HotSpot only finds that it is nested.
            machine.drain(ctx);
        }
        machine.step(
                ctx, machine.barriers(Op.change("unlock", machine.names.name(ctx, o)), Model.Accessing.MONITOR, null));
        if (m.count == 1) {
            letGo(ctx, m);
            machine.left(ctx, m);
        } else {
            nested(ctx); // It has it still.
        }
        if (--m.count == 0) {
            m.owner = null;
        }
    }

    /** The objects the JDK's own code locks (see {@link #hostEnter}) that a thread of this run made. */
    private final WeakIdentityMap<Boolean> runsOwn = new WeakIdentityMap<>();

    /**
     * An object the JDK's java.io code may lock (a stream, a {@code jdk.internal.misc.InternalLock}), made on a thread
     * of this run: its lock is the run's ({@link #hostEnter}). One made elsewhere (the host's {@code System.err}) is
     * left as it is.
     */
    void madeByRun(Object o) {
        synchronized (runsOwn) {
            runsOwn.put(o, Boolean.TRUE);
        }
    }

    boolean isRunsOwn(Object o) {
        synchronized (runsOwn) {
            return runsOwn.get(o) != null;
        }
    }

    /**
     * The JDK's own code (outside, uninstrumented) locking an object of the run's: a java.io stream's
     * {@code InternalLock} or its monitor, held while it calls the program's stream, which takes steps. The run's
     * monitor on the object is taken first, so a second thread waits in the schedule, never for the real lock, which
     * only the holder of the run's then takes. While only one thread has ever taken it (a stream a thread keeps to
     * itself, the most common case), it takes no step: no other thread can tell, as C2 elides a lock that doesn't
     * escape. It is still an acquire and a release under a memory model, so a second thread that comes later sees
     * what the first did under it.
     */
    void hostEnter(Ctx ctx, Object o) {
        Monitor m = monitors.get(o);
        if (m == null) {
            m = made();
            m.biased = ctx;
            monitors.put(o, m);
        }
        if (m.biased != ctx) {
            m.biased = null;
            monitorEnter(ctx, o);
            return;
        }
        unseen(o);
        machine.drain(ctx);
        m.owner = ctx;
        m.count++;
        machine.compiler.barrier(ctx);
        machine.acquire(ctx, m);
    }

    /** {@code o}'s monitor is taken or let go with no step: a search that goes by the steps is told. */
    private void unseen(Object o) {
        String name = machine.names.nameIfAny(o); // Not named here: names count, and this is no use of it that shows.
        machine.engine().unseen(name == null ? UNNAMED : Op.change("lock unseen", name));
    }

    private static final Op UNNAMED = Op.change("lock unseen", Op.ANYTHING);

    /** After {@link #hostEnter}'s lock is let go. */
    void hostExit(Ctx ctx, Object o) {
        Monitor m = monitors.get(o);
        if (m == null || m.biased != ctx) {
            monitorExit(ctx, o);
            return;
        }
        if (machine.engine().over() || m.owner != ctx) {
            return;
        }
        unseen(o);
        machine.drain(ctx);
        machine.release(ctx, m);
        if (--m.count == 0) {
            m.owner = null;
        }
    }

    /**
     * A monitor the JDK's code takes in a call the program made, unseen: a copy's own ({@link CopyBlocking}), or the
     * one a call into the JDK's class outside takes ({@code JdkCallsRt.jdkLock}). Free, or the thread's own, it is
     * taken with no step, as the call was the step; held by another thread (one running the program's lambda under
     * it), the thread waits for it in the schedule, as a step. An acquire under a memory model either way.
     */
    void jdkEnter(Ctx ctx, Object o) {
        if (o == null) {
            throw new NullPointerException();
        }
        Monitor m = monitors.computeIfAbsent(o, this::made);
        if (m.owner != null && m.owner != ctx) {
            monitorEnter(ctx, o);
            machine.jdkSync.resumed(ctx); // As after any step in the JDK's code (CopyBlocking.resumes).
            return;
        }
        unseen(o);
        machine.drain(ctx);
        if (m.count == 0) {
            m.tookEnded = tookEnded(ctx, o);
        }
        m.biased = null;
        m.owner = ctx;
        m.count++;
        machine.compiler.barrier(ctx);
        machine.entered(ctx, m, m.count > 1);
    }

    /** After {@link #jdkEnter}: a release, with no step; whoever waits for the monitor may take it at its next step. */
    void jdkExit(Ctx ctx, Object o) {
        if (machine.engine().over()) {
            return;
        }
        Monitor m = owned(ctx, o, null);
        unseen(o);
        machine.drain(ctx);
        machine.release(ctx, m);
        if (--m.count == 0) {
            m.owner = null;
        }
    }

    /**
     * {@code monitorenter} on an object the rewriter found never escapes its method: with the compiler layer, C2's
     * escape analysis elides the lock (and its barriers), as nobody else can ever take it.
     */
    void monitorEnterUnshared(Ctx ctx, Object o, int code) {
        if (!lockElision(code)) {
            monitorEnter(ctx, o);
        }
    }

    void monitorExitUnshared(Ctx ctx, Object o, int code) {
        if (!lockElision(code)) {
            monitorExit(ctx, o);
        }
    }

    /** Whether a lock that never escapes is elided in the code of the class {@code code} ({@code Sandbox.lockElision(scope)}). */
    private boolean lockElision(int code) {
        return machine.compiler.lockElision(code);
    }

    /** Threads holding a monitor across an exit that C2 coarsened with the enter that follows it. */
    private final Map<String, Object> coarsened = new HashMap<>();

    /**
     * A {@code monitorexit} followed straight away by a {@code monitorenter} on the same object (the rewriter found):
     * with the compiler layer, C2 may coarsen the two blocks into one (a choice), so the monitor is kept and nothing
     * is released, drained or ordered between them.
     */
    void monitorExitCoarsenable(Ctx ctx, Object o, int code) {
        if (machine.compiler.lockCoarsening(code)
                && !machine.engine().over()
                && !machine.initialising(ctx)
                && monitors.get(o) != null
                && monitors.get(o).heldBy(ctx)
                && ctx.choose(
                                "the next synchronized block on " + machine.names.name(ctx, o),
                                List.of("after a release", "coarsened into this one"),
                                0.3)
                        == 1) {
            coarsened.put(ctx.id(), o);
            return;
        }
        monitorExit(ctx, o);
    }

    /** A path from a coarsened block that leaves without the next block on its monitor (a loop's last iteration): it goes now. */
    void coarsenedEnd(Ctx ctx) {
        Object kept = coarsened.remove(ctx.id());
        if (kept != null) {
            monitorExit(ctx, kept);
        }
    }

    void monitorEnterCoarsenable(Ctx ctx, Object o) {
        Object kept = coarsened.remove(ctx.id());
        if (kept != o) {
            if (kept != null) {
                monitorExit(ctx, kept); // Not the enter it was kept for (the rewriter's pairing says it can't be).
            }
            monitorEnter(ctx, o);
        }
    }

    /** The monitor of {@code o}, which must be held: by the {@code call} of that name, whose null fails as the JVM's; null: by an exit. */
    private Monitor owned(Ctx ctx, Object o, String call) {
        if (o == null) {
            throw call == null ? new NullPointerException() : machine.nulls().call(call, null);
        }
        Monitor m = monitors.get(o);
        if (m == null || !m.heldBy(ctx)) {
            throw new IllegalMonitorStateException("current thread is not owner");
        }
        return m;
    }

    void objWait(Ctx ctx, Object o, long millis) throws InterruptedException {
        Monitor m = owned(ctx, o, "wait");
        machine.parking.throwIfInterrupted(ctx, "wait");
        String name = machine.names.name(ctx, o);
        int held = m.count;
        machine.drain(ctx);
        // With a timeout, the step after which the clock has one more deadline to go to: it says so.
        Op unlock = machine.barriers(Op.change("wait: unlock", name), Model.Accessing.MONITOR, null);
        ctx.step(millis == 0 ? unlock : unlock.using(Op.TIME));
        Thread awaited = asThread(o);
        boolean endWakes = awaited != null && !m.tookEnded;
        machine.left(ctx, m);
        m.waiting.add(ctx);
        m.inflated = true;
        m.owner = null;
        m.count = 0;
        long deadline = millis == 0 ? Engine.NEVER : ctx.afterMillis(millis);
        Thread me = machine.threads.currentThread(ctx);
        if (!machine.parking.spurious(ctx, "wait")) {
            Op wake = Op.change("wake from wait on", name);
            machine.virtualThreads.block(
                    ctx,
                    Time.timed(endWakes ? wake.using(machine.threads.endOf(awaited)) : wake, deadline),
                    () -> !m.waiting.contains(ctx)
                            || endWakes && machine.threads.hasEnded(ctx, awaited)
                            || machine.parking.isInterrupted(me),
                    deadline,
                    false);
        }
        // Notified (taken off the wait set by a notify), the wait returns normally, any interrupt left pending: the
        // JLS (17.2.4) lets a wait that is both notified and interrupted throw only if the notification goes to
        // another waiter, and the simplest way to never lose it is not to throw.
        boolean notified = !m.waiting.remove(ctx) || endWakes && machine.threads.hasEnded(ctx, awaited);
        machine.virtualThreads.block(
                ctx,
                taking(o, machine.barriers(Op.change("lock", name), Model.Accessing.MONITOR, null)),
                () -> m.owner == null,
                Engine.NEVER,
                machine.config.jvm().monitorsPin());
        took(ctx, m);
        m.tookEnded = tookEnded(ctx, o);
        m.owner = ctx;
        machine.compiler.barrier(ctx); // The monitor again: what the guarded wait's loop reads is read afresh.
        m.count = held;
        machine.entered(ctx, m, false);
        if (!notified) {
            machine.parking.throwIfInterrupted(ctx, null);
        }
    }

    void objNotify(Ctx ctx, Object o, boolean all) {
        Monitor m = owned(ctx, o, all ? "notifyAll" : "notify");
        ctx.step(Op.change(all ? "notifyAll" : "notify", machine.names.name(ctx, o)));
        if (all) {
            m.waiting.clear();
        } else if (!m.waiting.isEmpty()) {
            List<String> who = new ArrayList<>();
            for (Ctx w : m.waiting) {
                who.add(w.name());
            }
            m.waiting.remove(ctx.choose("notify wakes", who, 0.5)); // The JVM may wake any waiter.
        }
    }

    boolean holdsLock(Ctx ctx, Object o) {
        if (o == null) {
            throw new NullPointerException();
        }
        Monitor m = monitors.get(o);
        return m != null && m.heldBy(ctx);
    }

    boolean holdsMonitor(Ctx ctx) {
        for (Object o : monitors.keys()) {
            if (monitors.get(o).heldBy(ctx)) {
                return true;
            }
        }
        return false;
    }

    /** A process died: its threads hold no monitor and wait on none. */
    void released(List<Ctx> threads) {
        monitors.forEach((o, m) -> {
            if (m.owner != null && threads.contains(m.owner)) {
                m.owner = null;
                m.count = 0;
            }
            m.waiting.removeAll(threads);
        });
    }

    /** For the collector: whoever holds or waits on a monitor can reach its object. */
    void roots(Consumer<Object> root) {
        monitors.forEach((o, m) -> {
            if (m.owner != null || !m.waiting.isEmpty()) {
                root.accept(o);
            }
        });
    }
}
