package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Hooks for the program's monitors: {@code synchronized} blocks and methods, {@code wait}, {@code notify} and
 * {@code Thread.holdsLock}, on the run's monitors ({@link Monitors}).
 */
public final class MonitorsRt {
    private MonitorsRt() {}

    public static void monitorEnter(Object o) {
        StackRoom.toLeaveAMonitor();
        Ctx c = ctx();
        Machine.of(c).monitors.monitorEnter(c, o);
    }

    public static void monitorExit(Object o) {
        Ctx c = ctx();
        Machine.of(c).monitors.monitorExit(c, o);
    }

    /**
     * A {@code monitorenter} in a copy's code ({@link CopyBlocking}): a step only if another thread holds it. On a
     * thread no run started, nothing: the copy's code is the run's.
     */
    public static void jdkEnter(Object o) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).monitors.jdkEnter(c, o);
            Machine.of(c).uses.locked(c);
        }
    }

    /** A {@code monitorexit} in a copy's code. */
    public static void jdkExit(Object o) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).monitors.jdkExit(c, o);
        }
    }

    /** A lock on an object that never escapes its method: C2 elides it. {@code code}: the class the block is in ({@link Sites#codeId}). */
    public static void monitorEnterUnshared(Object o, int code) {
        StackRoom.toLeaveAMonitor();
        Ctx c = ctx();
        Machine.of(c).monitors.monitorEnterUnshared(c, o, code);
    }

    public static void monitorExitUnshared(Object o, int code) {
        Ctx c = ctx();
        Machine.of(c).monitors.monitorExitUnshared(c, o, code);
    }

    /** An exit followed straight away by an enter on the same object: C2 may coarsen the two blocks into one. */
    public static void monitorExitCoarsenable(Object o, int code) {
        Ctx c = ctx();
        Machine.of(c).monitors.monitorExitCoarsenable(c, o, code);
    }

    /** Where a path from a coarsened block leaves without reaching the next block on its monitor ({@code Machine.coarsenedEnd}). */
    public static void coarsenedEnd() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).monitors.coarsenedEnd(c);
        }
    }

    public static void monitorEnterCoarsenable(Object o) {
        StackRoom.toLeaveAMonitor();
        Ctx c = ctx();
        Machine.of(c).monitors.monitorEnterCoarsenable(c, o);
    }

    @InsteadOf(value = "java.lang.Object#wait", in = InsteadOf.Code.ALL, subclasses = true)
    public static void objWait(Object o) throws InterruptedException {
        Ctx c = ctx();
        Machine.of(c).monitors.objWait(c, o, 0);
    }

    @InsteadOf(value = "java.lang.Object#wait", in = InsteadOf.Code.ALL, subclasses = true)
    public static void objWait(Object o, long millis) throws InterruptedException {
        TimeRt.timeout(millis);
        Ctx c = ctx();
        Machine.of(c).monitors.objWait(c, o, millis);
    }

    @InsteadOf(value = "java.lang.Object#notify", in = InsteadOf.Code.ALL, subclasses = true)
    public static void objNotify(Object o) {
        Ctx c = ctx();
        Machine.of(c).monitors.objNotify(c, o, false);
    }

    @InsteadOf(value = "java.lang.Object#notifyAll", in = InsteadOf.Code.ALL, subclasses = true)
    public static void objNotifyAll(Object o) {
        Ctx c = ctx();
        Machine.of(c).monitors.objNotify(c, o, true);
    }

    @InsteadOf(value = "java.lang.Object#wait", in = InsteadOf.Code.ALL, subclasses = true)
    public static void objWait(Object o, long millis, int nanos) throws InterruptedException {
        objWait(o, TimeRt.roundedUp(millis, nanos));
    }

    @InsteadOf(value = "java.lang.Thread.holdsLock", in = InsteadOf.Code.ALL, subclasses = true)
    public static boolean holdsLock(Object o) {
        Ctx c = ctx();
        return Machine.of(c).monitors.holdsLock(c, o);
    }
}
