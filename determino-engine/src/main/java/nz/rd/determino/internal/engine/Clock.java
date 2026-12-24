package nz.rd.determino.internal.engine;

/**
 * The run's virtual clock, as an agent: enabled while some thread waits for a deadline (or a machine's agent for its
 * {@link Engine.Internal#due} time); its step moves the clock toward the nearest one. Time passes when the machine has
 * nothing to do, or, if the scenario lets it ({@link Config#busyTime}), at any moment, a pause at most.
 * The time itself is the engine's ({@link Engine.Spi#now}), which the spinners' turn ({@link SpinTurn}) also moves.
 */
final class Clock extends Engine.Internal {
    private final Engine engine;

    Clock(Engine engine) {
        super("clock", Engine.Rank.LAZY);
        this.engine = engine;
        onlyWhenQuiet = !engine.config.busyTime();
    }

    /** The nearest time after now that a thread or an agent waits for; {@link Engine#NEVER} if none waits. */
    long nextDeadline() {
        long now = engine.now;
        long next = Engine.NEVER;
        for (ProgramThread t : engine.unfinished) {
            if (!t.done && t.guard != null && t.deadline > now) {
                next = Math.min(next, t.deadline);
            }
        }
        for (Engine.Internal i : engine.order.machine) {
            if (i != this) {
                long due = i.due();
                if (due != Engine.NEVER && due > now) {
                    next = Math.min(next, due);
                }
            }
        }
        return next;
    }

    @Override
    protected Op pending() {
        return Op.change("tick", Op.TIME);
    }

    @Override
    protected boolean enabled() {
        // Time passes when the machine has nothing to do. Or, if the scenario lets it, at any moment.
        return nextDeadline() != Engine.NEVER && (engine.config.busyTime() || quiet());
    }

    /** Nothing can step and nobody is spinning: all there is left to happen is for time to pass. */
    private boolean quiet() {
        return engine.order.idle() && !engine.turn.enabled();
    }

    @Override
    protected void step(Engine.Spi spi) {
        // To the next deadline. Ahead of work (only where the scenario lets time pass while busy), no further than
        // a pause: a timeout seconds away doesn't fire because one thread was passed over once.
        long gap = nextDeadline() - engine.now;
        engine.now += quiet() ? gap : Math.min(gap, engine.config.fairness().maxPause());
    }
}
