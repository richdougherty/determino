package nz.rd.determino.internal.sandbox;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Where injected faults strike in the program's code ({@link Faults}): an {@code OutOfMemoryError} at an allocation, a
 * {@code StackOverflowError} on entering a method, a failure at the start of a static initialiser. Off a run's threads,
 * nothing.
 */
public final class FaultsRt {
    private FaultsRt() {}

    /** Before an allocation of the program's own code: where an injected OutOfMemoryError may be thrown. */
    public static void allocation(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).heap.allocation(c, site);
        }
    }

    /** Entering a method of the program's: where an injected {@code StackOverflowError} strikes. */
    public static void methodEntry(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).faults.methodEntry(c, site);
        }
    }

    /** The start of a static initialiser of the program's: where an injected failure of it strikes. */
    public static void classInit(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).faults.classInit(c, site);
        }
    }

    /**
     * Rewritten code has just made {@code e}, an OutOfMemoryError: the run's own, to be
     * told apart from the host JVM's ({@link #handled}). Also for the ones the run itself injects ({@code Faults.create}).
     */
    public static void made(Throwable e) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).faults.made(e);
        }
    }

    /** A handler of the program's has caught {@code e} (Faults.handled): not to keep, if it is the end of the run. */
    public static void handled(Throwable e) {
        Ctx c = Engine.current();
        if (c != null) {
            c.engine().caught(e);
            Machine.of(c).faults.handled(c, e);
            Machine.of(c).nulls().explain(e);
        }
    }

    /** A handler of the program's has caught {@code e}, of a type that can be the JVM's for a null, or be caused by it. */
    public static void explain(Throwable e) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).nulls().explain(e);
        }
    }
}
