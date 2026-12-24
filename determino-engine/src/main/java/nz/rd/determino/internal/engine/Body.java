package nz.rd.determino.internal.engine;

import nz.rd.determino.run.Outcome;

/**
 * A thread's code, as the engine runs it. Each thread of a run has a real thread of its own, but only one of them
 * runs at a time, and it reaches the engine only through {@code ctx}. Anything it throws ends the run as
 * {@code THREW}, and the outcome keeps a copy ({@link Outcome#thrown}).
 */
public interface Body {
    void run(Ctx ctx) throws Exception;
}
