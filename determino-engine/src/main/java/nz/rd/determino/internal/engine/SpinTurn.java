package nz.rd.determino.internal.engine;

/**
 * The spinners' turn: enabled while a thread stands aside ({@link Ctx#pause}) that has not had one; its step lets
 * each of them go on, and takes the time a turn of spinning takes. After every thread in the usual order: a thread
 * that waits by spinning spins again when no thread can do anything else. Before the clock: a thread that spins is
 * running, and a timeout a second away doesn't fire because nothing else was; time passes for it a turn at a time,
 * longer each turn it finds nothing changed.
 */
final class SpinTurn extends Engine.Internal {
    /** Its id, which oracles may look for. */
    static final String ID = "spin";
    /** What a thread standing aside waits for besides a change to what it looked at: the spinners' turn. */
    static final Object SPINNING = Op.sentinel("spinning");

    private static final Op TURN = Op.change("a turn for", SPINNING);
    private static final Op TURN_TAKING_TIME = TURN.changing(Op.TIME);
    /**
     * How many turns a spinner takes at {@code Fairness.spin} each before they lengthen: the bounded spins the JDK
     * makes before it parks (LinkedTransferQueue's and SynchronousQueue's 128, Exchanger's 1024) take about what
     * they take on a JVM, and a timeout elsewhere doesn't fire in the middle of one.
     */
    private static final int STEADY_SPINS = 1024;

    private final Engine engine;

    SpinTurn(Engine engine) {
        super(ID, Engine.Rank.LAZY);
        this.engine = engine;
    }

    @Override
    protected Op pending() {
        return engine.config.fairness().spin() == 0 ? TURN : TURN_TAKING_TIME;
    }

    @Override
    protected boolean enabled() {
        if (engine.standers > 0) {
            for (ProgramThread t : engine.unfinished) {
                // Not "and nothing has disturbed it": a step that changes what a spinner looked at would then
                // take the turn away, and it says nothing of the kind.
                if (!t.done && t.standing != null && !t.turned) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected void step(Engine.Spi spi) {
        // What it takes depends on the standing threads' own histories and nothing else: a step that doesn't
        // conflict with this one (it would have to pause, or step out of a pause) can't change it.
        Engine.Fairness fairness = engine.config.fairness();
        long spin = fairness.spin(), took = Long.MAX_VALUE;
        // Longer each turn only when nothing else could have happened: a turn taken ahead of a thread that
        // can step (a departure; a scheduler that likes the turn) is a short spin, however many there have been.
        boolean alone = engine.order.idle();
        for (ProgramThread t : engine.unfinished) {
            if (!t.done && t.standing != null) {
                t.turned = true;
                took = Math.min(took, alone ? spin << Math.min(Math.max(t.quiet - STEADY_SPINS, 0), 40) : spin);
            }
        }
        if (took != Long.MAX_VALUE) {
            // Not past the next deadline: whoever waits for that goes on at its time, not at a spinner's.
            // With nobody to wait for, no longer than the clock's own pause.
            long now = engine.now;
            long next = engine.clock.nextDeadline();
            engine.now = next > now && next != Engine.NEVER
                    ? Math.min(now + took, next)
                    : now + Math.min(took, fairness.maxPause());
        }
    }
}
