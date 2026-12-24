package nz.rd.determino.internal.sandbox;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/** The run's virtual clock, as the program reads it: each read a step that uses the time. */
final class Time {
    private final Machine machine;

    Time(Machine machine) {
        this.machine = machine;
    }

    /** The virtual time of the run's last read of the clock (0 before any): for what the run times on its own. */
    volatile long lastRead;

    /** {@code System.nanoTime}: virtual nanoseconds since the run began. */
    long nanoTime(Ctx ctx) {
        machine.step(ctx, Op.use("read the time", Op.TIME));
        return lastRead = ctx.now();
    }

    /** {@link #nanoTime(Ctx)}, at a call site of the program's. */
    long nanoTime(Ctx ctx, int siteId) {
        machine.step(
                ctx, Op.use("read the time", Op.TIME).at(machine.site(siteId).where()));
        return ctx.now();
    }

    /**
     * A wait with a deadline uses the clock as well as what it waits for: a tick can let it go on, and its going on
     * (or not) is one deadline fewer for the clock to go to.
     */
    static Op timed(Op op, long deadline) {
        return deadline == Engine.NEVER ? op : op.using(Op.TIME);
    }
}
