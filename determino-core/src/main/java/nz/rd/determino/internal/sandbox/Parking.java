package nz.rd.determino.internal.sandbox;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * The per-thread flags that wake blocked calls: {@code LockSupport}'s park permits and the threads' interrupt
 * status. Parking, unparking, interrupting and testing the status are steps, and under a memory model whoever sees
 * a permit or an interrupt has seen what the thread that gave it had. Interrupts from outside the program and
 * spurious wakeups are injected here, where the scenario asks for them.
 */
final class Parking {
    private final Machine machine;

    Parking(Machine machine) {
        this.machine = machine;
    }

    /** A thread's park permit. An object, which the guard of a parked thread keeps: it is asked at every step of the run. */
    private static final class Permit {
        boolean given;
    }

    private final Map<String, Permit> permits = new HashMap<>();

    private Permit permit(Ctx thread) {
        return permits.computeIfAbsent(thread.id(), id -> new Permit());
    }

    /** What unpark and park synchronise through, under a model where they do: one object per thread. */
    private final Map<String, Object> parkers = new HashMap<>();

    /**
     * {@code Unsafe.park}: returns at once if the thread has its permit or is interrupted, else when it is given
     * one, is interrupted, or the time comes; or, with spurious wakeups, for no reason. An interrupt leaves the
     * status set.
     */
    void park(Ctx ctx, boolean absolute, long time) {
        parkIt(ctx, absolute, time);
        machine.wasNative(ctx);
    }

    private void parkIt(Ctx ctx, boolean absolute, long time) {
        machine.compiler.barrier(ctx); // A call the compiler can't see into.
        machine.drain(ctx);
        injectInterrupt(ctx, "park");
        long deadline = deadline(ctx, absolute, time);
        if (deadline != Engine.NEVER) {
            machine.step(ctx, Op.use("read the time", Op.TIME));
            deadline = deadline(ctx, absolute, time); // Again: time may have passed before that step.
        }
        Thread me = machine.threads.currentThread(ctx);
        Permit permit = permit(ctx);
        if (!permit.given && !isInterrupted(me) && spurious(ctx, "park")) {
            return;
        }
        machine.virtualThreads.block(
                ctx,
                Time.timed(machine.jdkSync.park(machine.nativeCall(Op.change("park", "permit of " + ctx.id()))), deadline),
                () -> permit.given || isInterrupted(me),
                deadline,
                null);
        if (permit.given) {
            permit.given = false;
            Object parker = parkers.computeIfAbsent(ctx.id(), id -> "parker of " + id);
            if (machine.model != null && machine.model.parkingSynchronises()) {
                machine.model.acquire(ctx, parker);
            }
            machine.uses.acquire(ctx, parker); // Always: what the hardware gives, so never a false report.
        }
    }

    private static long deadline(Ctx ctx, boolean absolute, long time) {
        if (!absolute) {
            return time == 0 ? Engine.NEVER : ctx.afterNanos(time);
        }
        long millis = time - TimeRt.EPOCH_MILLIS;
        return millis > Engine.NEVER / 1_000_000 ? Engine.NEVER : millis * 1_000_000;
    }

    /** What each thread that is parked says it is parked for, if it does ({@code LockSupport.getBlocker}). */
    private final Map<Thread, Object> blockers = new IdentityHashMap<>();

    void park(Ctx ctx, Object blocker, boolean isAbsolute, long time) {
        setBlocker(ctx, blocker);
        try {
            park(ctx, isAbsolute, time);
        } finally {
            setBlocker(ctx, null);
        }
    }

    /** Not a step: who asks ({@link #blocker}) may ask before or after any step of the thread. */
    void setBlocker(Ctx ctx, Object blocker) {
        Thread me = machine.threads.currentThread(ctx);
        if (blocker == null) {
            blockers.remove(me);
        } else {
            blockers.put(me, blocker);
        }
    }

    /** {@link #blocker}, not a step: for a deadlock's report. A copy of LockSupport writes it to the thread's field. */
    Object blockerOf(Thread t) {
        Object blocker = blockers.get(t);
        return blocker != null ? blocker : machine.unsafe.kept(t, "parkBlocker");
    }

    Object blocker(Ctx ctx, Thread t) {
        // As Thread.getState: it goes by what the thread is at, which any step of its own may have changed.
        machine.step(ctx, Op.change("getBlocker", Op.ANYTHING));
        return blockers.get(java.util.Objects.requireNonNull(t));
    }

    void unpark(Ctx ctx, Thread thread) {
        Ctx target = thread == null ? null : machine.threads.lookForStarted(ctx, thread, "unpark");
        if (target == null) {
            return; // Not started: there is nobody to wake.
        }
        machine.drain(ctx);
        machine.step(
                ctx,
                machine.nativeCall(Op.change("unpark", "permit of " + target.id()))
                        .using(machine.threads.startOf(ctx, thread)));
        unparked(ctx, target);
    }

    private void unparked(Ctx ctx, Ctx target) {
        Object parker = parkers.computeIfAbsent(target.id(), id -> "parker of " + id);
        if (machine.model != null && machine.model.parkingSynchronises()) {
            machine.model.release(ctx, parker);
        }
        machine.uses.release(ctx, parker);
        permit(target).given = true;
        machine.wasNative(ctx);
    }

    // ---- interrupts: a status per thread, which blocking calls watch ----

    /** Threads whose interrupt status is set (by the Thread object: a thread not yet started can be interrupted). */
    final IdentityHashMap<Thread, Boolean> interrupted = new IdentityHashMap<>();

    /**
     * How many times running a thread has interrupted itself after an InterruptedException took the interrupt, as code
     * that can't pass the exception on should. Another thread's interrupt starts the count again.
     */
    private final IdentityHashMap<Thread, Integer> kept = new IdentityHashMap<>();

    /**
     * From how many a turn takes time: a loop of waits, each ended at once by the interrupt kept, waits all the same,
     * for something other than the interrupt, and may be the only thread that can step. It isn't seen as a spin, as it
     * may read the clock, and its interrupts are changes. Fewer aren't a loop.
     */
    private static final int KEEPS = 3;
    /** Each turn from there takes twice the last's time, from a millisecond, up to 2 to this many. */
    private static final int LONGEST_TURN = 4;

    /** Whether {@code t}'s interrupt status is set: asked by every blocked thread's guard, so the empty set is quick. */
    boolean isInterrupted(Thread t) {
        return !interrupted.isEmpty() && interrupted.containsKey(t);
    }

    private String statusOf(Thread t) {
        Ctx c = machine.threads.ctxOf.get(t);
        return "interrupt status of " + (c != null ? c.id() : t.getName());
    }

    /**
     * {@code Thread.interrupt}: sets the status and wakes the thread from whatever interruptible call it is
     * blocked in. It may wake anyone, so it is a step that conflicts with every other. Whoever sees the status
     * has seen what the interrupter had. As HotSpot does it, it also unparks the thread: one that isn't parked has a permit then,
     * so its next park returns at once, even if the status has been cleared by then (an InterruptedException did, say).
     */
    void interrupt(Ctx ctx, Thread t) {
        machine.drain(ctx);
        machine.step(
                ctx, Op.change("interrupt " + statusOf(t).substring("interrupt status of ".length()), Op.ANYTHING));
        machine.release(ctx, t);
        boolean putBack = !isInterrupted(t);
        interrupted.put(t, true);
        Ctx target = machine.threads.ctxOf.get(t);
        if (target != null) { // Started: before that it has no permit to give.
            unparked(ctx, target);
        }
        if (t != machine.threads.currentThread(ctx)) {
            kept.remove(t);
        } else if (putBack) {
            Integer times = kept.computeIfPresent(t, (k, n) -> n + 1);
            if (times != null && times >= KEEPS && !machine.initialising(ctx)) {
                machine.virtualThreads.block(
                        ctx,
                        Op.use("go round, the interrupt kept,", Op.TIME),
                        () -> false,
                        ctx.afterMillis(1L << Math.min(times - KEEPS, LONGEST_TURN)),
                        null);
            }
        }
    }

    boolean isInterrupted(Ctx ctx, Thread t) {
        machine.step(ctx, Op.use("isInterrupted", statusOf(t)));
        boolean set = isInterrupted(t);
        if (set) {
            machine.acquire(ctx, t);
        }
        return set;
    }

    /**
     * Whether the calling thread's interrupt status is set, leaving it set: not a step (a guard's question, for I/O
     * an interrupt wakes). {@link #interruptSeen} is the same once the thread acts on it.
     */
    boolean interruptPending(Ctx ctx) {
        return isInterrupted(machine.threads.currentThread(ctx));
    }

    /** {@link #interruptPending}, and if set, what interrupted it happens before what the thread does next. */
    boolean interruptSeen(Ctx ctx) {
        return interruptSeen(ctx, machine.threads.currentThread(ctx));
    }

    /**
     * Whether {@code t}'s interrupt status is set, not a step: a copy's code asking, unseen ({@link CopyBlocking}). If
     * set, what interrupted it happens before what the calling thread does next.
     */
    boolean interruptSeen(Ctx ctx, Thread t) {
        boolean set = isInterrupted(t);
        if (set) {
            machine.acquire(ctx, t);
        }
        return set;
    }

    /** {@code Thread.interrupted()} in a copy's code, unseen: tests and clears the status, not a step. */
    boolean interruptTaken(Ctx ctx) {
        Thread me = machine.threads.currentThread(ctx);
        boolean set = interrupted.remove(me) != null;
        if (set) {
            machine.acquire(ctx, me);
        }
        return set;
    }

    /** {@code Thread.interrupted()}: tests and clears the calling thread's status. */
    boolean interrupted(Ctx ctx) {
        Thread me = machine.threads.currentThread(ctx);
        machine.step(ctx, Op.change("interrupted", statusOf(me)));
        boolean set = interrupted.remove(me) != null;
        if (set) {
            machine.acquire(ctx, me);
        }
        return machine.tried(ctx, set); // Found clear, it cleared nothing: a loop that asks again only looked.
    }

    /**
     * On entry to an interruptible blocking call ({@code where} non-null), an interrupt from outside the program
     * may arrive first, if the scenario injects them. Then, if the status is set, clears it and throws.
     */
    void throwIfInterrupted(Ctx ctx, String where) throws InterruptedException {
        if (where != null) {
            injectInterrupt(ctx, where);
        }
        Thread me = machine.threads.currentThread(ctx);
        if (interrupted.remove(me) != null) {
            kept.putIfAbsent(me, 0);
            machine.acquire(ctx, me);
            throw new InterruptedException();
        }
    }

    /** The same for {@code Thread.sleep}, on entry or as it wakes: only a platform thread's has a message on a JVM. */
    void throwIfSleepInterrupted(Ctx ctx, boolean entry) throws InterruptedException {
        try {
            throwIfInterrupted(ctx, entry ? "sleep" : null);
        } catch (InterruptedException e) {
            throw VirtualThreads.isVirtual(machine.threads.currentThread(ctx))
                    ? e
                    : new InterruptedException("sleep interrupted");
        }
    }

    void injectInterrupt(Ctx ctx, String where) {
        if (machine.config.options().interruptible() != null
                && !machine.initialising(ctx)
                && machine.config.options().interruptible().test(ctx.name())
                && ctx.choose("an interrupt from outside, at " + where, List.of("none", "interrupted"), 0.1) == 1) {
            interrupted.put(machine.threads.currentThread(ctx), true);
            permit(ctx).given = true;
        }
    }

    /** Whether a wait, park or select returns now with nobody having woken it (only with spurious wakeups on). */
    boolean spurious(Ctx ctx, String where) {
        return machine.config.jvm().spuriousWakeups()
                && !machine.initialising(ctx)
                && ctx.choose("a spurious wakeup from " + where, List.of("none", "woken"), 0.1) == 1;
    }
}
