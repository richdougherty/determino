package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Hooks for the program's memory accesses: its reads and writes of fields and array elements,
 * {@code System.arraycopy}, its constructors' writes of final fields, and what a call hands over. Each goes to the
 * run's memory model ({@link Memory}).
 */
public final class MemoryRt {
    private MemoryRt() {}

    // ---- fields ----

    /**
     * The site of a field access whose class wasn't known when its own was rewritten (one that a class loader of the
     * program's defined): {@code owner} is the class the JVM links the access to.
     */
    public static int linked(int site, Class<?> owner) {
        Ctx c = ctx();
        return Machine.of(c).memory.linked(c, site, owner);
    }

    public static int getI(Object o, int site) {
        Ctx c = ctx();
        return toInt(Machine.of(c).memory.read(c, o, site));
    }

    public static long getJ(Object o, int site) {
        Ctx c = ctx();
        return (Long) Machine.of(c).memory.read(c, o, site);
    }

    public static float getF(Object o, int site) {
        Ctx c = ctx();
        return (Float) Machine.of(c).memory.read(c, o, site);
    }

    public static double getD(Object o, int site) {
        Ctx c = ctx();
        return (Double) Machine.of(c).memory.read(c, o, site);
    }

    public static Object getA(Object o, int site) {
        Ctx c = ctx();
        return Machine.of(c).memory.read(c, o, site);
    }

    // A load split into its issue and its read at the value's first use (Machine.issue, Machine.resolve): a load left
    // pending issues 0 (null), which the resolve replaces before anything uses it.

    public static int issueI(Object o, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.issue(c, o, site);
        return v == null ? 0 : toInt(v);
    }

    public static long issueJ(Object o, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.issue(c, o, site);
        return v == null ? 0L : (Long) v;
    }

    public static float issueF(Object o, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.issue(c, o, site);
        return v == null ? 0f : (Float) v;
    }

    public static double issueD(Object o, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.issue(c, o, site);
        return v == null ? 0d : (Double) v;
    }

    public static Object issueA(Object o, int site) {
        Ctx c = ctx();
        return Machine.of(c).memory.issue(c, o, site);
    }

    public static int issueStaticI(int site) {
        return issueI(null, site);
    }

    public static long issueStaticJ(int site) {
        return issueJ(null, site);
    }

    public static float issueStaticF(int site) {
        return issueF(null, site);
    }

    public static double issueStaticD(int site) {
        return issueD(null, site);
    }

    public static Object issueStaticA(int site) {
        return issueA(null, site);
    }

    public static int resolveI(int issued, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.resolve(c, site);
        return v == Memory.NOT_PENDING ? issued : toInt(v);
    }

    public static long resolveJ(long issued, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.resolve(c, site);
        return v == Memory.NOT_PENDING ? issued : (Long) v;
    }

    public static float resolveF(float issued, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.resolve(c, site);
        return v == Memory.NOT_PENDING ? issued : (Float) v;
    }

    public static double resolveD(double issued, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.resolve(c, site);
        return v == Memory.NOT_PENDING ? issued : (Double) v;
    }

    public static Object resolveA(Object issued, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.resolve(c, site);
        return v == Memory.NOT_PENDING ? issued : v;
    }

    public static int getStaticI(int site) {
        return getI(null, site);
    }

    public static long getStaticJ(int site) {
        return getJ(null, site);
    }

    public static float getStaticF(int site) {
        return getF(null, site);
    }

    public static double getStaticD(int site) {
        return getD(null, site);
    }

    public static Object getStaticA(int site) {
        return getA(null, site);
    }

    public static void putI(Object o, int value, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.write(c, o, value, site);
    }

    public static void putJ(Object o, long value, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.write(c, o, value, site);
    }

    public static void putF(Object o, float value, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.write(c, o, value, site);
    }

    public static void putD(Object o, double value, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.write(c, o, value, site);
    }

    public static void putA(Object o, Object value, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.write(c, o, value, site);
    }

    public static void putStaticI(int value, int site) {
        putI(null, value, site);
    }

    public static void putStaticJ(long value, int site) {
        putJ(null, value, site);
    }

    public static void putStaticF(float value, int site) {
        putF(null, value, site);
    }

    public static void putStaticD(double value, int site) {
        putD(null, value, site);
    }

    public static void putStaticA(Object value, int site) {
        putA(null, value, site);
    }

    // ---- array elements: xaload(array, index, site), xastore(array, index, value, site) ----

    public static int aloadI(Object a, int i, int site) {
        Ctx c = ctx();
        return toInt(Machine.of(c).memory.arrayRead(c, a, i, site));
    }

    public static long aloadJ(Object a, int i, int site) {
        Ctx c = ctx();
        return (Long) Machine.of(c).memory.arrayRead(c, a, i, site);
    }

    public static float aloadF(Object a, int i, int site) {
        Ctx c = ctx();
        return (Float) Machine.of(c).memory.arrayRead(c, a, i, site);
    }

    public static double aloadD(Object a, int i, int site) {
        Ctx c = ctx();
        return (Double) Machine.of(c).memory.arrayRead(c, a, i, site);
    }

    /** A byte or boolean array's element (BALOAD serves both), as the JVM's int. */
    public static int aloadB(Object a, int i, int site) {
        Ctx c = ctx();
        Object v = Machine.of(c).memory.arrayRead(c, a, i, site);
        return v instanceof Boolean b ? (b ? 1 : 0) : (Byte) v;
    }

    public static Object aloadA(Object a, int i, int site) {
        Ctx c = ctx();
        return Machine.of(c).memory.arrayRead(c, a, i, site);
    }

    public static void getStep(Object o, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.readStep(c, o, site);
    }

    public static void aloadStep(Object a, int i, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.arrayReadStep(c, a, i, site);
    }

    public static void astoreI(Object a, int i, int v, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.arrayWrite(c, a, i, v, site);
    }

    public static void astoreJ(Object a, int i, long v, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.arrayWrite(c, a, i, v, site);
    }

    public static void astoreF(Object a, int i, float v, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.arrayWrite(c, a, i, v, site);
    }

    public static void astoreD(Object a, int i, double v, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.arrayWrite(c, a, i, v, site);
    }

    public static void astoreA(Object a, int i, Object v, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.arrayWrite(c, a, i, v, site);
    }

    /** A field's value as the JVM's int: booleans, bytes, chars and shorts are ints on its stack. */
    private static int toInt(Object v) {
        return v instanceof Boolean b ? (b ? 1 : 0) : v instanceof Character ch ? ch : ((Number) v).intValue();
    }

    /** {@code System.arraycopy} in the program's code, at a call site: see {@code Machine.arraycopy}. */
    @InsteadOf(value = "java.lang.System.arraycopy", in = InsteadOf.Code.NOT_COPIES, site = true)
    public static void arraycopy(Object src, int srcPos, Object dest, int destPos, int length, int site) {
        Ctx c = Engine.current();
        if (c == null) {
            System.arraycopy(src, srcPos, dest, destPos, length);
            return;
        }
        Machine.of(c).memory.arraycopy(c, src, srcPos, dest, destPos, length, site);
    }

    /** Just before a call into instrumented code: what its arguments were loaded by ({@link Sites.HandOver}). Takes no step. */
    public static void handOver(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).memory.handOver(c, site);
        }
    }

    /** On entering a method: one of its reference parameters ({@link Sites.Parameter}). Takes no step. */
    public static void parameter(Object value, int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).memory.parameter(c, value, site);
        }
    }

    /** A constructor is about to write one of its class's final fields: a step, under every model. */
    public static void finalWriting(Object o, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.finalWriting(c, o, site);
    }

    /** A constructor has written one of its class's final fields (the JVM's own write). */
    public static void finalWritten(Object o, int site) {
        Ctx c = ctx();
        Machine.of(c).memory.finalWritten(c, o, site);
    }

    /** The end of a constructor that wrote a volatile field of its class, and whose class has no final ones. */
    public static void volatileConstructorEnd() {
        Ctx c = ctx();
        Machine.of(c).memory.volatileConstructorEnd(c);
    }

    /** The end of a constructor of {@code declaringClass}: its final fields freeze. */
    public static void freeze(Object o, String declaringClass) {
        Ctx c = ctx();
        Machine.of(c).memory.freeze(c, o, declaringClass);
    }
}
