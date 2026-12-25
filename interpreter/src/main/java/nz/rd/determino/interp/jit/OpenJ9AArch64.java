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
 * OpenJ9 on AArch64 with the atomic instructions (LSE), from the spec's openj9.md (0.63.1, JDK 21; the S rows seen in
 * the JIT's code). Its one JIT stands for both C1 and C2. FULL is DMB ISH, LOAD DMB ISHLD, STORE DMB ISHST.
 * Compiled: M1, S6 plain and opaque are LDR, STR; M2, S6 acquire and volatile reads LDR, DMB LD; M3, S7 a release
 * write DMB ST, STR; M4, S7 a volatile write DMB ST, STR, DMB; M7, M9, S9 updates are CASAL, SWPAL, LDADDAL; M10, S8
 * the fences; M12, S11 a constructor's end is DMB ST.
 * Interpreter (not looked at in machine code): M5 opaque, acquire and release are volatile (M2, M4); M8 an update is a
 * store barrier, the atomic instruction and a full barrier; M11 full, acquire and release fences only; M12 is taken to
 * hold; a plain access isn't described and is taken as LDR, STR.
 * The page's W1 (M3, M4 weaker than Java) is kept as it is: this is what the JVM does.
 */
final class OpenJ9AArch64 extends AccessCode {
    private final boolean interpreted;

    OpenJ9AArch64(Memory mem, Platform.Tier tier) {
        super(mem);
        this.interpreted = tier == Platform.Tier.INTERPRETER;
    }

    private boolean plain(Mode mode) {
        return mode == Mode.PLAIN || (!interpreted && mode == Mode.OPAQUE);
    }

    @Override
    public Object read(int t, Loc loc, long va, Mode mode) {
        Object v = mem.load(t, loc, va, LoadKind.PLAIN);
        if (!plain(mode)) {
            mem.barrier(t, Barrier.LOAD);
        }
        return v;
    }

    @Override
    public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
        if (!plain(mode)) {
            mem.barrier(t, Barrier.STORE);
        }
        mem.store(t, loc, v, va, vd, StoreKind.PLAIN);
        if (mode == Mode.VOLATILE || (interpreted && mode != Mode.PLAIN)) {
            mem.barrier(t, Barrier.FULL);
        }
    }

    /** Compare-and-set and exchange, S9: CASAL in every mode. getAndSet and getAndAdd volatile are the same here. */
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
     * getAndSet, getAndAdd. S9: getAndSetAcquire is LDR, DMB LD, CASAL; getAndSetRelease LDR, CASAL. (getAndAdd's
     * acquire and release forms have no row.)
     */
    @Override
    public Object swap(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        if (!interpreted && (mode == Mode.ACQUIRE || mode == Mode.RELEASE)) {
            mem.load(t, loc, va, LoadKind.PLAIN);
            if (mode == Mode.ACQUIRE) {
                mem.barrier(t, Barrier.LOAD);
            }
        }
        return update(t, loc, va, vd, update, mode);
    }

    @Override
    public void fence(int t, Fence fence) {
        mem.barrier(t, switch (fence) {
            case FULL -> Barrier.FULL;
            case ACQUIRE -> Barrier.LOAD;
            case RELEASE -> interpreted ? Barrier.STORE : Barrier.FULL;
            case LOAD_LOAD -> compiledOnly(Barrier.LOAD);
            case STORE_STORE -> compiledOnly(Barrier.FULL);
        });
    }

    private Barrier compiledOnly(Barrier b) {
        if (interpreted) {
            throw new Unmodelled("OpenJ9's interpreter loadLoadFence, storeStoreFence on AArch64 (openj9.md M11)");
        }
        return b;
    }

    @Override
    public void finalFieldsSet(int t) {
        mem.barrier(t, Barrier.STORE);
    }
}
