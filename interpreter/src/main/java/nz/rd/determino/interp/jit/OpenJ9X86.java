package nz.rd.determino.interp.jit;

import java.util.function.UnaryOperator;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.Unmodelled;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.cpu.Memory.Barrier;
import nz.rd.determino.interp.cpu.Memory.LoadKind;
import nz.rd.determino.interp.cpu.Memory.StoreKind;

/**
 * OpenJ9 on x86-64, from the spec's openj9.md (0.63.1, JDK 21; the S rows seen in the JIT's code, the M rows without
 * an S row only believed). Its one JIT stands for both C1 and C2.
 * Compiled: M1, M2, S1 every read is a MOV; M3, M4, S2 a volatile write is MOV and a locked or, every other write a
 * MOV (M6: lazySet too); M7, M9, S4 every update is a locked instruction; M10, S3 all five fences are a locked or;
 * M12 nothing ends a constructor.
 * Interpreter (not looked at in machine code): M5 opaque, acquire and release are volatile; M8 an update is a store
 * barrier, the atomic instruction and a full barrier; M11 gives no x86-64 fence; a plain access isn't described and
 * is taken as a MOV.
 */
final class OpenJ9X86 extends AccessCode {
    private final boolean interpreted;

    OpenJ9X86(Memory mem, Platform.Tier tier) {
        super(mem);
        this.interpreted = tier == Platform.Tier.INTERPRETER;
    }

    @Override
    public Object read(int t, Loc loc, long va, Mode mode) {
        return mem.load(t, loc, va, LoadKind.PLAIN);
    }

    @Override
    public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
        mem.store(t, loc, v, va, vd, StoreKind.PLAIN);
        if (mode == Mode.VOLATILE || (interpreted && mode != Mode.PLAIN)) {
            mem.barrier(t, Barrier.FULL);
        }
    }

    /** Compare-and-set and exchange; also serves getAndSet and getAndAdd (see {@link #swap}). */
    @Override
    public Object update(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        if (interpreted) {
            mem.barrier(t, Barrier.STORE);
        }
        Object old = mem.atomic(t, loc, va, vd, update, LoadKind.ACQUIRE, StoreKind.RELEASE);
        if (interpreted) {
            mem.barrier(t, Barrier.FULL);
        }
        return old;
    }

    /**
     * getAndSet, getAndAdd. S4: in the acquire and release forms of getAndSet a MOV reads first, then LOCK CMPXCHG.
     * (getAndAdd's acquire and release forms have no row.)
     */
    @Override
    public Object swap(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        if (!interpreted && (mode == Mode.ACQUIRE || mode == Mode.RELEASE)) {
            mem.load(t, loc, va, LoadKind.PLAIN);
        }
        return update(t, loc, va, vd, update, mode);
    }

    @Override
    public void fence(int t, Fence fence) {
        if (interpreted) {
            throw new Unmodelled("OpenJ9's interpreter fences on x86-64 (openj9.md M11 gives none)");
        }
        mem.barrier(t, Barrier.FULL);
    }

    @Override
    public void finalFieldsSet(int t) {}
}
