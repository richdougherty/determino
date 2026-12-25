package nz.rd.determino.interp.jit;

import java.util.function.UnaryOperator;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.Unmodelled;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.cpu.Memory.Barrier;
import nz.rd.determino.interp.cpu.Memory.LoadKind;
import nz.rd.determino.interp.cpu.Memory.StoreKind;
import nz.rd.determino.interp.sched.Chooser;

/**
 * What one JVM's compiler makes of each Java access: the instructions, given to the processor's memory. Java's access
 * modes end here; below this layer there are only loads, stores, atomic instructions and barriers.
 *
 * <p>Each table is written from a page of the spec, named at the table. The interpreter, the runtime (monitors,
 * parking, start and join) and the natives (Unsafe, and through it VarHandle) all come through here.
 */
public abstract class AccessCode {
    public enum Mode { PLAIN, OPAQUE, ACQUIRE, RELEASE, VOLATILE }

    public enum Fence { FULL, ACQUIRE, RELEASE, LOAD_LOAD, STORE_STORE }

    protected final Memory mem;

    protected AccessCode(Memory mem) {
        this.mem = mem;
    }

    public Memory memory() {
        return mem;
    }

    /** A read in {@code mode}; a volatile field read by bytecode is {@code VOLATILE}. The value's dependency is {@link Memory#lastDep}. */
    public abstract Object read(int thread, Loc loc, long addressDep, Mode mode);

    public abstract void write(int thread, Loc loc, Object value, long addressDep, long dataDep, Mode mode);

    /**
     * compareAndSet, compareAndExchange, getAndSet, getAndAdd: reads, and writes what {@code update} gives unless that
     * is {@link Memory#NO_WRITE}; returns what was read.
     */
    public abstract Object update(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, Mode mode);

    /** getAndSet, getAndAdd and the bitwise forms, where a JVM's code for them differs from a compare's; else as {@link #update}. */
    public Object swap(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, Mode mode) {
        return update(thread, loc, addressDep, dataDep, update, mode);
    }

    public abstract void fence(int thread, Fence fence);

    /**
     * How an access of a long or a double reaches memory: whole, or as two accesses, of its low and of its high word
     * ({@link Loc#low}, {@link Loc#high}), each of which this code is then asked for by itself. Whole on every
     * 64-bit platform; a 32-bit one has a table (jit.TwoWords).
     */
    public Wide.Words words(Wide access) {
        return Wide.Words.WHOLE;
    }

    /** For an access that is two words: whether the high word is first. Where the order is not defined, a choice of the run. */
    public boolean highFirst(Wide.Words words) {
        return words == Wide.Words.HIGH_THEN_LOW;
    }

    /** Whether any access is ever two words here. */
    public boolean splitsWide() {
        return false;
    }

    /** The end of a constructor that set a final field. */
    public abstract void finalFieldsSet(int thread);

    public static AccessCode of(Platform p, Memory mem, Chooser chooser) {
        return switch (p.arch()) {
            case SEQUENTIAL -> new Direct(mem);
            case WEAKEST -> new TwoWords(new JavaWords(mem), TwoWords.JAVA, chooser);
            case X86_64 -> switch (p.vm()) {
                case HOTSPOT -> new HotSpotX86(mem, p.tier());
                case OPENJ9 -> new OpenJ9X86(mem, p.tier());
            };
            case AARCH64 -> switch (p.vm()) {
                case HOTSPOT -> new HotSpotAArch64(mem, p.tier(), p.jdk());
                case OPENJ9 -> new OpenJ9AArch64(mem, p.tier());
            };
            case X86_32 -> new TwoWords(sixtyFourBit(p, Platform.Arch.X86_64, mem, chooser), TwoWords.X86_32(p.tier()), chooser);
            case ARM32 -> new TwoWords(sixtyFourBit(p, Platform.Arch.AARCH64, mem, chooser), TwoWords.ARM32(p.tier()), chooser);
            case PPC64 -> switch (p.vm()) {
                case HOTSPOT -> new HotSpotPower(mem, p.tier());
                case OPENJ9 -> new OpenJ9Power(mem, p.tier());
            };
        };
    }

    /** The rest of a 32-bit platform's code: its 64-bit relative's table. Only HotSpot's 32-bit ports have been read. */
    private static AccessCode sixtyFourBit(Platform p, Platform.Arch relative, Memory mem, Chooser chooser) {
        if (p.vm() != Platform.Vm.HOTSPOT) {
            throw new Unmodelled(p.vm() + " on " + p.arch() + " (only HotSpot's 32-bit ports have a table)");
        }
        return of(new Platform(relative, p.vm(), p.tier(), p.jdk(), p.os()), mem, chooser);
    }

    /** No compiler: each access is one access of the memory, as strong as the memory is. */
    static final class Direct extends AccessCode {
        Direct(Memory mem) {
            super(mem);
        }

        @Override
        public Object read(int t, Loc loc, long va, Mode mode) {
            return mem.load(t, loc, va, mode == Mode.PLAIN ? LoadKind.PLAIN : LoadKind.ACQUIRE);
        }

        @Override
        public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
            mem.store(t, loc, v, va, vd, mode == Mode.PLAIN ? StoreKind.PLAIN : StoreKind.RELEASE);
        }

        @Override
        public Object update(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
            return mem.atomic(t, loc, va, vd, update, LoadKind.ACQUIRE, StoreKind.RELEASE);
        }

        @Override
        public void fence(int t, Fence fence) {
            mem.barrier(t, Barrier.FULL);
        }

        @Override
        public void finalFieldsSet(int t) {}
    }

    /**
     * HotSpot on x86-64, from the spec's hotspot-x86.md: M1, M2 every read is a MOV; M3 a volatile write is MOV and a
     * locked add; M5 opaque and release writes are that too in C1 and a bare MOV in C2; M6 to M8 every compare-and-set
     * and exchange is a locked instruction (or a loop that ends in one); B1 the full fence is a locked add; B2 the
     * other fences are nothing in compiled code; B3 nothing ends a constructor. The interpreter's column (a handle's
     * access inside a native call, XCHG) is taken as C1's: both are a store and then a full barrier.
     */
    static final class HotSpotX86 extends AccessCode {
        private final Platform.Tier tier;

        HotSpotX86(Memory mem, Platform.Tier tier) {
            super(mem);
            this.tier = tier;
        }

        @Override
        public Object read(int t, Loc loc, long va, Mode mode) {
            return mem.load(t, loc, va, LoadKind.PLAIN);
        }

        @Override
        public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
            mem.store(t, loc, v, va, vd, StoreKind.PLAIN);
            if (mode == Mode.VOLATILE || (mode != Mode.PLAIN && tier != Platform.Tier.C2)) {
                mem.barrier(t, Barrier.FULL);
            }
        }

        @Override
        public Object update(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
            return mem.atomic(t, loc, va, vd, update, LoadKind.ACQUIRE, StoreKind.RELEASE);
        }

        @Override
        public void fence(int t, Fence fence) {
            if (fence == Fence.FULL || tier == Platform.Tier.INTERPRETER) {
                mem.barrier(t, Barrier.FULL);
            }
        }

        @Override
        public void finalFieldsSet(int t) {}
    }

    /**
     * HotSpot on AArch64, from the spec's hotspot-aarch64.md, with the atomic instructions of ARMv8.1 (LSE).
     * C2: M1 plain and opaque are LDR, STR; M2 acquire and volatile reads LDAR; M3 a volatile write STLR; M4 a release
     * write is the release barrier (B4: a full DMB in JDK 21) and STR; M5 volatile compare-and-set and exchange are
     * one instruction with acquire and release; M6 the acquire ones are an instruction with release only, then DMB LD;
     * M7 the release ones the release barrier, then that instruction; B1 to B3 the fences; B5 a constructor's end is a
     * full DMB in JDK 21's C2, DMB ST in 25 and in C1.
     * C1: L1 plain LDR, STR; L2 every other read LDR then DMB LD; L3 every other write DMB, STR, DMB; L4 to L6
     * compare-and-set and exchange an instruction with acquire and release, then DMB (the acquire form: LDR, DMB LD
     * first). The interpreter tier is taken as C1's.
     */
    static final class HotSpotAArch64 extends AccessCode {
        private final boolean c2;
        private final int jdk;

        HotSpotAArch64(Memory mem, Platform.Tier tier, int jdk) {
            super(mem);
            this.c2 = tier == Platform.Tier.C2;
            this.jdk = jdk;
        }

        @Override
        public Object read(int t, Loc loc, long va, Mode mode) {
            if (mode == Mode.PLAIN || (c2 && mode == Mode.OPAQUE)) {
                return mem.load(t, loc, va, LoadKind.PLAIN);
            }
            if (c2) {
                return mem.load(t, loc, va, LoadKind.ACQUIRE);
            }
            Object v = mem.load(t, loc, va, LoadKind.PLAIN);
            long dep = mem.lastDep();
            mem.barrier(t, Barrier.LOAD);
            return keep(v, dep);
        }

        private long kept;

        private Object keep(Object v, long dep) {
            kept = dep;
            return v;
        }

        @Override
        public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
            if (mode == Mode.PLAIN || (c2 && mode == Mode.OPAQUE)) {
                mem.store(t, loc, v, va, vd, StoreKind.PLAIN);
            } else if (!c2) {
                mem.barrier(t, Barrier.FULL);
                mem.store(t, loc, v, va, vd, StoreKind.PLAIN);
                mem.barrier(t, Barrier.FULL);
            } else if (mode == Mode.VOLATILE) {
                mem.store(t, loc, v, va, vd, StoreKind.RELEASE);
            } else {
                mem.barrier(t, Barrier.FULL);
                mem.store(t, loc, v, va, vd, StoreKind.PLAIN);
            }
        }

        @Override
        public Object update(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
            if (!c2) {
                Object old = mem.atomic(t, loc, va, vd, update, LoadKind.ACQUIRE, StoreKind.RELEASE);
                mem.barrier(t, Barrier.FULL);
                return old;
            }
            switch (mode) {
                case ACQUIRE -> {
                    Object old = mem.atomic(t, loc, va, vd, update, LoadKind.PLAIN, StoreKind.RELEASE);
                    mem.barrier(t, Barrier.LOAD);
                    return old;
                }
                case RELEASE -> {
                    mem.barrier(t, Barrier.FULL);
                    return mem.atomic(t, loc, va, vd, update, LoadKind.PLAIN, StoreKind.RELEASE);
                }
                case PLAIN, OPAQUE -> {
                    return mem.atomic(t, loc, va, vd, update, LoadKind.PLAIN, StoreKind.RELEASE);
                }
                default -> {
                    return mem.atomic(t, loc, va, vd, update, LoadKind.ACQUIRE, StoreKind.RELEASE);
                }
            }
        }

        @Override
        public void fence(int t, Fence fence) {
            mem.barrier(t, switch (fence) {
                case FULL, RELEASE -> Barrier.FULL;
                case ACQUIRE, LOAD_LOAD -> Barrier.LOAD;
                case STORE_STORE -> Barrier.STORE;
            });
        }

        @Override
        public void finalFieldsSet(int t) {
            mem.barrier(t, c2 && jdk < 25 ? Barrier.FULL : Barrier.STORE);
        }
    }
}
