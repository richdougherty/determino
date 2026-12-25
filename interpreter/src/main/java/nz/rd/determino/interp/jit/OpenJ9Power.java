package nz.rd.determino.interp.jit;

import static nz.rd.determino.interp.jit.HotSpotPower.isync;
import static nz.rd.determino.interp.jit.HotSpotPower.lwsync;

import java.util.function.UnaryOperator;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.Unmodelled;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.cpu.Memory.Barrier;
import nz.rd.determino.interp.cpu.Memory.LoadKind;
import nz.rd.determino.interp.cpu.Memory.StoreKind;

/**
 * OpenJ9 on POWER8 and later, from the spec's openj9.md (0.63.1, JDK 21). Its one JIT stands for both C1 and C2.
 * Compiled: M1, S13 plain and opaque are load, store; S13 acquire and volatile reads load, isync with no branch on the
 * value (M2 says lwsync, which is POWER7's; W3); M3, S14 a release write lwsync, store; M4, S14 a volatile write
 * lwsync, store, sync; S16 every compare-and-set is lwsync; lwarx; leave on a mismatch; stwcx.; retry; sync; M10, S15
 * the fences; M12, S18 a constructor's end is lwsync.
 * Interpreter (not looked at in machine code): M5 opaque, acquire and release are volatile, with M2's load, lwsync and
 * M4's store; M11 full, acquire and release fences; M12 is taken to hold; M8's "store barrier" names no POWER
 * instruction, so updates are not modelled; a plain access isn't described and is taken as load, store.
 */
final class OpenJ9Power extends AccessCode {
    private final boolean interpreted;

    OpenJ9Power(Memory mem, Platform.Tier tier) {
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
            if (interpreted) {
                lwsync(mem, t);
            } else {
                isync(mem, t);
            }
        }
        return v;
    }

    @Override
    public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
        if (!plain(mode)) {
            lwsync(mem, t);
        }
        mem.store(t, loc, v, va, vd, StoreKind.PLAIN);
        if (mode == Mode.VOLATILE || (interpreted && mode != Mode.PLAIN)) {
            mem.barrier(t, Barrier.FULL);
        }
    }

    /** Compare-and-set and exchange, S16: a compare that fails leaves before the sync. Volatile swaps are the same. */
    @Override
    public Object update(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        if (interpreted) {
            throw new Unmodelled("OpenJ9's interpreter atomics on POWER (openj9.md M8)");
        }
        lwsync(mem, t);
        boolean[] wrote = new boolean[1];
        Object old = mem.atomic(t, loc, va, vd, seen -> {
            Object next = update.apply(seen);
            wrote[0] = next != Memory.NO_WRITE;
            return next;
        }, LoadKind.PLAIN, StoreKind.PLAIN);
        mem.branch(t, mem.lastDep());
        if (wrote[0]) {
            mem.barrier(t, Barrier.FULL);
        }
        return old;
    }

    /**
     * getAndSet, getAndAdd. S16: getAndSetAcquire is load, isync, then the loop; getAndSetRelease a load, then it.
     * (getAndAdd's acquire and release forms have no row.)
     */
    @Override
    public Object swap(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        if (!interpreted && (mode == Mode.ACQUIRE || mode == Mode.RELEASE)) {
            mem.load(t, loc, va, LoadKind.PLAIN);
            if (mode == Mode.ACQUIRE) {
                isync(mem, t);
            }
        }
        return update(t, loc, va, vd, update, mode);
    }

    @Override
    public void fence(int t, Fence fence) {
        if (interpreted && (fence == Fence.LOAD_LOAD || fence == Fence.STORE_STORE)) {
            throw new Unmodelled("OpenJ9's interpreter loadLoadFence, storeStoreFence on POWER (openj9.md M11)");
        }
        switch (fence) {
            case FULL -> mem.barrier(t, Barrier.FULL);
            case ACQUIRE, LOAD_LOAD -> isync(mem, t);
            case RELEASE, STORE_STORE -> lwsync(mem, t);
        }
    }

    @Override
    public void finalFieldsSet(int t) {
        lwsync(mem, t);
    }
}
