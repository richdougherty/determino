package nz.rd.determino.interp.jit;

import java.util.function.UnaryOperator;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.cpu.Memory.Barrier;
import nz.rd.determino.interp.cpu.Memory.LoadKind;
import nz.rd.determino.interp.cpu.Memory.StoreKind;

/**
 * No processor and no JVM: each Java access is ordered only as far as its access mode says. The platform to try a
 * program on when the question is "is this right on any JVM", not "on this one"; and, since java.util.concurrent is
 * written to the modes, the one that asks whether code relies on more than they give.
 *
 * <p>The modes, each adding to the one before (after Doug Lea's account of the JDK 9 modes; from memory, to be set
 * against a sourced page):
 * <ul>
 * <li>plain: nothing. Two reads of one variable by a thread may see its writes in either order; a long or double
 * may be read or written in halves (jit.TwoWords around this class); and a compiler may not read at all where it
 * knows a value (jit.Knows).
 * <li>opaque: the variable is whole and its writes are seen in one order; every read is made.
 * <li>acquire, release: a load that everything after it waits for; a store that waits for everything before it.
 * <li>volatile: both, and a volatile store is before every later load of its thread.
 * </ul>
 * Atomics as everywhere in the core. The end of a constructor that set a final field: the stores before it are
 * before the stores after it (the one that publishes the object among them).
 *
 * <p>What this is not. It is not the Java Language Specification's memory model, which is given as conditions on
 * whole executions and not as steps; it is the weakest machine this design can state. Still stronger than the
 * language in places: one variable's writes reach every thread in one order (cpu/AGENTS.md, storage); a thread's
 * plain stores to one variable keep their order and none is dropped; a dependency in the bytecode is kept.
 */
final class JavaWords extends AccessCode {
    JavaWords(Memory mem) {
        super(mem);
    }

    @Override
    public Object read(int t, Loc loc, long va, Mode mode) {
        return mem.load(t, loc, va, mode == Mode.PLAIN ? LoadKind.RACY : mode == Mode.OPAQUE || mode == Mode.RELEASE ? LoadKind.PLAIN : LoadKind.ACQUIRE);
    }

    @Override
    public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
        mem.store(t, loc, v, va, vd, mode == Mode.PLAIN || mode == Mode.OPAQUE || mode == Mode.ACQUIRE ? StoreKind.PLAIN : StoreKind.RELEASE);
        if (mode == Mode.VOLATILE) {
            mem.barrier(t, Barrier.FULL);
        }
    }

    @Override
    public Object update(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        return mem.atomic(t, loc, va, vd, update, LoadKind.ACQUIRE, StoreKind.RELEASE);
    }

    @Override
    public void fence(int t, Fence fence) {
        mem.barrier(t, switch (fence) {
            case FULL -> Barrier.FULL;
            case ACQUIRE, LOAD_LOAD -> Barrier.LOAD;
            case RELEASE -> Barrier.LWSYNC; // loads and stores before it against stores after
            case STORE_STORE -> Barrier.STORE;
        });
    }

    @Override
    public void finalFieldsSet(int t) {
        mem.barrier(t, Barrier.STORE);
    }
}
