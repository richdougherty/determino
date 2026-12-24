package nz.rd.determino.internal.sandbox;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Hooks at the heads of the program's loops, for the engine's spin detection ({@link Loops}): what a loop did since
 * its last turn, and the counts kept in it. Off a run's threads, nothing.
 */
public final class LoopsRt {
    private LoopsRt() {}

    /** The head of a loop that changes its own locals or calls code nobody sees inside: see {@link Ctx#work}. */
    public static void work(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).loops.work(c, site);
        }
    }

    /** The head of a loop whose only state of its own is the locals it carries round, after each is given to {@link #carry}. */
    public static void carried(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).loops.carried(c, site);
        }
    }

    /** A local a loop carries from one turn to the next, at its head: see {@link Ctx#carry}. */
    public static void carry(int value) {
        Ctx c = Engine.current();
        if (c != null) {
            c.carry(value);
        }
    }

    public static void carry(long value) {
        Ctx c = Engine.current();
        if (c != null) {
            c.carry(value);
        }
    }

    public static void carry(float value) {
        Ctx c = Engine.current();
        if (c != null) {
            c.carry(Float.floatToRawIntBits(value));
        }
    }

    public static void carry(double value) {
        Ctx c = Engine.current();
        if (c != null) {
            c.carry(Double.doubleToRawLongBits(value));
        }
    }

    public static void carry(Object value) {
        Ctx c = Engine.current();
        if (c != null) {
            c.carry(value);
        }
    }

    /** The start of a count kept in a loop ({@code turns++}): see {@link Ctx#counting}. */
    public static void counting() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).loops.counting(c);
        }
    }

    /** The end of a count kept in the loop at {@code site}: see {@link Ctx#counted}. */
    public static void counted(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).loops.counted(c, site);
        }
    }

    /** The head of a loop: see {@link Ctx#loop}. */
    public static void loop(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).loops.loop(c, site);
        }
    }
}
