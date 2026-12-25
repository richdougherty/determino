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
 * HotSpot on POWER (ppc64le), JDK 21 and 25, from the POWER table of the spec's hotspot-ports.md (C1 and C2 seen in
 * listings, the interpreter read). FULL is sync; twi on
 * a loaded value is {@link Memory#branch}. A loop of lwarx, stwcx. is an atomic with no order of its own (power.md A6).
 * P1 the store-load barrier of a volatile is before the load; T1 opaque, acquire and release are volatile in the
 * interpreter and C1 (but the C1 and C2 getAndSet rows, P6); P7 getAndSet's retry branch and isync order its read.
 * P2 (a failed weak compare-and-set skipping the isync) is not modelled: every compare form takes the isync.
 */
final class HotSpotPower extends AccessCode {
    private final Platform.Tier tier;
    private final boolean c2;

    HotSpotPower(Memory mem, Platform.Tier tier) {
        super(mem);
        this.tier = tier;
        this.c2 = tier == Platform.Tier.C2;
    }

    /** lwsync: all pairs but a store then a later load (power.md B2). */
    static void lwsync(Memory mem, int t) {
        mem.barrier(t, Barrier.LWSYNC);
    }

    /** isync: orders only behind a branch on a load (power.md B4, K5, K5a). */
    static void isync(Memory mem, int t) {
        mem.barrier(t, Barrier.ISYNC);
    }

    /** twi (or the loop's own branch) on the value just loaded, then isync. */
    private void branchIsync(int t) {
        mem.branch(t, mem.lastDep());
        isync(mem, t);
    }

    private boolean plain(Mode mode) {
        return mode == Mode.PLAIN || (c2 && mode == Mode.OPAQUE);
    }

    @Override
    public Object read(int t, Loc loc, long va, Mode mode) {
        if (plain(mode)) {
            return mem.load(t, loc, va, LoadKind.PLAIN);
        }
        if (!c2 || mode == Mode.VOLATILE) {
            mem.barrier(t, Barrier.FULL);
        }
        Object v = mem.load(t, loc, va, LoadKind.PLAIN);
        if (tier == Platform.Tier.C1) {
            lwsync(mem, t);
        } else {
            branchIsync(t);
        }
        return v;
    }

    @Override
    public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
        if (!plain(mode)) {
            lwsync(mem, t);
        }
        mem.store(t, loc, v, va, vd, StoreKind.PLAIN);
    }

    private Object loop(int t, Loc loc, long va, long vd, UnaryOperator<Object> update) {
        return mem.atomic(t, loc, va, vd, update, LoadKind.PLAIN, StoreKind.PLAIN);
    }

    /** The volatile form: sync; loop; then sync (interpreter) or isync (C1, C2). */
    private Object volatileLoop(int t, Loc loc, long va, long vd, UnaryOperator<Object> update) {
        mem.barrier(t, Barrier.FULL);
        Object old = loop(t, loc, va, vd, update);
        if (tier == Platform.Tier.INTERPRETER) {
            mem.barrier(t, Barrier.FULL);
        } else {
            branchIsync(t);
        }
        return old;
    }

    /**
     * Compare-and-set and exchange. In C1 and the interpreter every mode is volatile (T1). compareAndExchange there is
     * not read (in C1 a call out of the compiled code): taken as compare-and-set. C2's plain and opaque forms
     * (weakCompareAndSetPlain) have no row.
     */
    @Override
    public Object update(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        if (!c2 || mode == Mode.VOLATILE) {
            return volatileLoop(t, loc, va, vd, update);
        }
        switch (mode) {
            case ACQUIRE -> {
                Object old = loop(t, loc, va, vd, update);
                branchIsync(t);
                return old;
            }
            case RELEASE -> {
                lwsync(mem, t);
                return loop(t, loc, va, vd, update);
            }
            default -> throw new Unmodelled("HotSpot C2's weak plain or opaque compare-and-set on POWER (no row)");
        }
    }

    /**
     * getAndSet, getAndAdd. Volatile as {@link #update}. The acquire and release forms are those of getAndSet (P6;
     * getAndAdd's have no row). C1: a read (volatile, or plain) then the volatile loop. C2: a read, then isync or
     * lwsync, then the loop. The interpreter's are not read: volatile by T1.
     */
    @Override
    public Object swap(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        if (tier == Platform.Tier.INTERPRETER || (mode != Mode.ACQUIRE && mode != Mode.RELEASE)) {
            return update(t, loc, va, vd, update, mode);
        }
        if (!c2) {
            read(t, loc, va, mode == Mode.ACQUIRE ? Mode.VOLATILE : Mode.PLAIN);
            return volatileLoop(t, loc, va, vd, update);
        }
        read(t, loc, va, mode == Mode.ACQUIRE ? Mode.ACQUIRE : Mode.PLAIN);
        if (mode == Mode.RELEASE) {
            lwsync(mem, t);
            return loop(t, loc, va, vd, update);
        }
        Object old = loop(t, loc, va, vd, update);
        branchIsync(t);
        return old;
    }

    @Override
    public void fence(int t, Fence fence) {
        if (fence == Fence.FULL || tier == Platform.Tier.INTERPRETER) {
            mem.barrier(t, Barrier.FULL);
        } else {
            lwsync(mem, t);
        }
    }

    @Override
    public void finalFieldsSet(int t) {
        lwsync(mem, t);
    }
}
