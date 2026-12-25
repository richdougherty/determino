package nz.rd.determino.internal.sandbox;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.SystemProperties;

/**
 * What one JVM emits on one CPU for each Java access mode, fence and synchronisation action: data, not code. A
 * hardware model ({@link Arm} for multi-copy-atomic CPUs, {@link NonMca} for the others, {@link Tso}'s store buffers
 * for x86) applies it; the hardware's
 * rules stay in the model, the JVM's choices are here. The same hardware with another mapping is another JVM on that
 * CPU (OpenJ9's POWER code, say), with no new model code.
 *
 * <p>Each row cites the port's source for the JDK named in {@link #source}; a port that changes (POWER's volatile
 * handling did) gets a new mapping, which an edition names.
 *
 * @param name the CPU and JVM, for messages
 * @param source where the rows come from
 * @param loads per mode: a load and the barriers around it ({@link Jmm.Mode#RELEASE} isn't a load mode: as plain)
 * @param stores per mode: a store and the barriers around it ({@link Jmm.Mode#ACQUIRE} isn't a store mode: as plain)
 * @param rmws per mode: a read-modify-write (an exclusive pair or an atomic instruction) and its barriers
 * @param fences each {@code VarHandle} fence
 * @param constructorEnd the barrier at the end of a constructor of a class with final fields
 * @param constructorEndAfterVolatile whether a constructor that wrote a volatile field ends with it too (HotSpot does on
 *     the one port that sets {@code support_IRIW_for_not_multiple_copy_atomic_cpu}: PPC64)
 * @param monitorEnter the barrier after a monitor is entered, besides what an acquiring read-modify-write orders
 * @param monitorExit the barrier before the store that releases a monitor
 */
record Mapping(
        String name,
        String source,
        Map<Jmm.Mode, Access> loads,
        Map<Jmm.Mode, Access> stores,
        Map<Jmm.Mode, Rmw> rmws,
        Map<Model.Fence, Barrier> fences,
        Barrier constructorEnd,
        boolean constructorEndAfterVolatile,
        Barrier monitorEnter,
        Barrier monitorExit) {

    /**
     * A hardware barrier, as the pairs of accesses it orders: earlier reads or writes before later reads or writes.
     * Whether a barrier is also cumulative and sequentially consistent with other barriers is the hardware's: on a
     * non-multi-copy-atomic CPU only {@link #FULL} is ({@code sync}, {@code DMB}).
     */
    enum Barrier {
        NONE(false, false, false, false),
        /** ARMv8 and ARMv7 {@code DMB ISH}, POWER {@code sync} ({@code hwsync}), RISC-V {@code fence rw,rw}. */
        FULL(true, true, true, true),
        /** ARMv8 {@code DMB ISHLD}, RISC-V {@code fence r,rw}: earlier loads before everything later. */
        LOAD(true, true, false, false),
        /** ARMv8 and ARMv7 {@code DMB ISHST}, RISC-V {@code fence w,w}. */
        STORE_STORE(false, false, false, true),
        /**
         * POWER {@code lwsync}, RISC-V {@code fence.tso}: every pair but store-load, cumulative for those. Not
         * sequentially consistent with other barriers on POWER: it doesn't forbid SB or IRIW.
         */
        LIGHTWEIGHT(true, true, false, true),
        /** RISC-V {@code fence w,r}; x86's {@code lock addl} after a volatile store (x86 orders the rest itself). */
        STORE_LOAD(false, false, true, false),
        /**
         * POWER's control dependency and {@code isync} after a load ({@code twi; isync}, or {@code isync} after a
         * {@code stwcx.} loop): the thread's later accesses wait for the load, but not cumulatively. What the load saw is
         * not carried by the thread's later writes, so WRC and ISA2 with plain final reads stay allowed. HotSpot uses it
         * for acquiring loads and read-modify-writes; {@code LoadFence} is an {@code lwsync}.
         */
        ISYNC(true, true, false, false, false);

        final boolean loadLoad;
        final boolean loadStore;
        final boolean storeLoad;
        final boolean storeStore;
        /** Whether what it orders is cumulative: its later writes carry what the thread saw before it. */
        final boolean cumulative;

        Barrier(boolean loadLoad, boolean loadStore, boolean storeLoad, boolean storeStore) {
            this(loadLoad, loadStore, storeLoad, storeStore, true);
        }

        Barrier(boolean loadLoad, boolean loadStore, boolean storeLoad, boolean storeStore, boolean cumulative) {
            this.loadLoad = loadLoad;
            this.loadStore = loadStore;
            this.storeLoad = storeLoad;
            this.storeStore = storeStore;
            this.cumulative = cumulative;
        }
    }

    /** What a load or store instruction itself orders, besides its barriers. */
    enum Kind {
        /** {@code LDR}, {@code STR}, {@code ld}, {@code st}. */
        PLAIN,
        /** ARMv8 {@code LDAR}: later accesses are after it; after an earlier {@code STLR}. */
        ACQUIRE,
        /** ARMv8 {@code STLR}: after every earlier access. */
        RELEASE,
        /**
         * A plain instruction with a barrier that gives it the order of {@link #ACQUIRE} (a load, the barrier after it) or
         * {@link #RELEASE} (a store, the barrier before it), but not the order between the two: it is no {@code LDAR} that waits
         * for an earlier {@code STLR}, nor an {@code STLR} that a later {@code LDAR} waits for.
         */
        BY_BARRIER
    }

    /** An access: a barrier before, the instruction, a barrier after. */
    record Access(Barrier before, Kind kind, Barrier after) {
        static final Access PLAIN = new Access(Barrier.NONE, Kind.PLAIN, Barrier.NONE);
    }

    /**
     * A read-modify-write: a barrier before, what its read orders and whether its write releases (ARMv8's
     * {@code LDAXR}/{@code STLXR}), a barrier after.
     *
     * @param read {@link Kind#ACQUIRE}, {@link Kind#BY_BARRIER} or {@link Kind#PLAIN}
     * @param storeFirst whether its store too comes before what follows, as an acquiring and releasing atomic
     *     instruction's does ({@code CASAL}); an exclusive pair's doesn't, only its load
     */
    record Rmw(Barrier before, Kind read, boolean releases, Barrier after, boolean storeFirst) {
        Rmw(Barrier before, boolean acquires, boolean releases, Barrier after) {
            this(before, acquires ? Kind.ACQUIRE : Kind.PLAIN, releases, after, false);
        }
    }

    /** HotSpot's mapping for the CPU a hardware model stands for; null for SEQUENTIAL and the JMM, which have none. */
    static Mapping hotSpot(nz.rd.determino.MemoryModel model) {
        Mapping right = switch (model) {
            case X86_64 -> HOTSPOT_X86_64;
            case ARM64 -> SystemProperties.flag(SystemProperties.INTERNAL_ARM64_LSE, false)
                    ? HOTSPOT_AARCH64_LSE
                    : HOTSPOT_AARCH64;
            case ARM32 -> HOTSPOT_ARM32;
            case POWER -> HOTSPOT_PPC64;
            case SEQUENTIAL, JMM -> null;
        };
        String broken = SystemProperties.text(SystemProperties.INTERNAL_BROKEN_MAPPING);
        return right == null || broken == null ? right : right.without(Set.of(broken.split(",")));
    }

    /** This mapping with nothing in {@code rows} to order anything: {@link SystemProperties#INTERNAL_BROKEN_MAPPING}. */
    private Mapping without(Set<String> rows) {
        boolean all = rows.contains("all");
        Set<String> known = new HashSet<>(Set.of("all", "constructorEnd", "monitorEnter", "monitorExit"));
        Mapping broken = new Mapping(
                name + " without " + rows,
                source,
                without("load.", loads, Access.PLAIN, rows, known),
                without("store.", stores, Access.PLAIN, rows, known),
                without("rmw.", rmws, new Rmw(Barrier.NONE, false, false, Barrier.NONE), rows, known),
                without("fence.", fences, Barrier.NONE, rows, known),
                all || rows.contains("constructorEnd") ? Barrier.NONE : constructorEnd,
                constructorEndAfterVolatile,
                all || rows.contains("monitorEnter") ? Barrier.NONE : monitorEnter,
                all || rows.contains("monitorExit") ? Barrier.NONE : monitorExit);
        if (!known.containsAll(rows)) { // A test that breaks nothing by a slip would show nothing.
            throw new IllegalArgumentException("no such rows among " + rows + ": " + new TreeSet<>(known));
        }
        return broken;
    }

    private static <K extends Enum<K>, V> Map<K, V> without(
            String kind, Map<K, V> them, V nothing, Set<String> rows, Set<String> known) {
        Map<K, V> left = new EnumMap<>(them);
        left.replaceAll((k, v) -> {
            known.add(kind + k);
            return rows.contains("all") || rows.contains(kind + k) ? nothing : v;
        });
        return left;
    }

    /**
     * Whether a monitor's entry comes after the reads of the thread's read-modify-writes, in every mode: on POWER each is a
     * load-and-reserve, which waits for the earlier ones to commit, as there is one reservation. (The stepwise model of POWER
     * has it; herd7's file doesn't.)
     */
    boolean updatesReadInOrder() {
        return source.contains("cpu/ppc");
    }

    Access load(Jmm.Mode mode) {
        return loads.getOrDefault(mode, Access.PLAIN);
    }

    Access store(Jmm.Mode mode) {
        return stores.getOrDefault(mode, Access.PLAIN);
    }

    Rmw rmw(Jmm.Mode mode) {
        return rmws.get(mode);
    }

    Barrier fence(Model.Fence fence) {
        return fences.get(fence);
    }

    private static Map<Model.Fence, Barrier> fences(
            Barrier full, Barrier acquire, Barrier release, Barrier loadLoad, Barrier storeStore) {
        Map<Model.Fence, Barrier> m = new EnumMap<>(Model.Fence.class);
        m.put(Model.Fence.FULL, full);
        m.put(Model.Fence.ACQUIRE, acquire);
        m.put(Model.Fence.RELEASE, release);
        m.put(Model.Fence.LOAD_LOAD, loadLoad);
        m.put(Model.Fence.STORE_STORE, storeStore);
        return m;
    }

    private static <T> Map<Jmm.Mode, T> modes(T plain, T opaque, T acquire, T release, T volatile_) {
        Map<Jmm.Mode, T> m = new EnumMap<>(Jmm.Mode.class);
        m.put(Jmm.Mode.PLAIN, plain);
        m.put(Jmm.Mode.OPAQUE, opaque);
        m.put(Jmm.Mode.ACQUIRE, acquire);
        m.put(Jmm.Mode.RELEASE, release);
        m.put(Jmm.Mode.VOLATILE, volatile_);
        return m;
    }

    private static final Barrier N = Barrier.NONE;
    private static final Access P = Access.PLAIN;

    /**
     * HotSpot on x86_64 (JDK 21), applied by {@link Tso}'s store buffers: every load and store is a plain {@code mov}
     * in every mode, x86 ordering all but store-load itself; HotSpot follows a volatile store with a locked
     * instruction ({@code MemBarVolatile}: {@code membar(StoreLoad)} is {@code lock addl [rsp], 0},
     * {@code cpu/x86/macroAssembler_x86.hpp}; {@code share/gc/shared/c2/barrierSetC2.cpp}, {@code C2AccessFence}: a
     * trailing {@code MemBarVolatile} where the port isn't IRIW-supporting). Every read-modify-write is a
     * {@code lock}-prefixed instruction, a full barrier in any mode. {@code fullFence} is the same {@code lock addl};
     * the other fences emit nothing (they stay compiler barriers, which {@link CompilerLayer} keeps). A monitor's
     * exit is a {@code lock cmpxchg} (legacy locking, JDK 21's default), or once it is inflated, a plain store
     * ({@link Tso#unlocked}).
     */
    static final Mapping HOTSPOT_X86_64 = new Mapping(
            "x86_64 (HotSpot)",
            "OpenJDK 21 src/hotspot/cpu/x86/x86_64.ad, macroAssembler_x86.hpp (membar), share/gc/shared/c2/barrierSetC2.cpp",
            modes(P, P, P, P, P),
            modes(P, P, P, P, new Access(N, Kind.PLAIN, Barrier.STORE_LOAD)),
            modes(
                    new Rmw(Barrier.FULL, false, false, Barrier.FULL),
                    new Rmw(Barrier.FULL, false, false, Barrier.FULL),
                    new Rmw(Barrier.FULL, false, false, Barrier.FULL),
                    new Rmw(Barrier.FULL, false, false, Barrier.FULL),
                    new Rmw(Barrier.FULL, false, false, Barrier.FULL)),
            fences(Barrier.FULL, N, N, N, N),
            N,
            false,
            Barrier.FULL,
            Barrier.FULL);

    /**
     * HotSpot on AArch64 (JDK 21): {@code src/hotspot/cpu/aarch64/aarch64.ad} ({@code ldar}/{@code stlr} for volatile
     * accesses, the {@code MemBar} nodes they make unnecessary elided), {@code macroAssembler_aarch64.cpp}
     * ({@code cmpxchg} with {@code acquire}/{@code release}), {@code membar} ({@code DMB ISH} for anything with
     * StoreLoad, {@code ISHLD} for LoadLoad|LoadStore, {@code ISHST} for StoreStore). A plain read-modify-write
     * orders nothing.
     *
     * <p>Read from the code that JDK 21.0 and 25.0 compile: only a volatile store is an {@code STLR}. C2 makes a
     * {@code setRelease} of a {@code DMB ISH} (on 25, on some CPUs, {@code DMB ISHST; DMB ISHLD}) and a plain {@code STR}, and an
     * acquiring compare-and-set of an {@code LDXR} or {@code CASL} and a {@code DMB ISHLD}. A releasing one's store does release
     * ({@code STLXR}, {@code CASL}). The barriers order more than {@link Kind#BY_BARRIER} says (other accesses among
     * themselves); left out, on the weak side, as a JVM may well use an {@code STLR} there.
     *
     * <p>{@code getAndSetAcquire} and the other acquiring get-and-updates are a loop that begins with an {@code LDAR}, which an
     * earlier {@code STLR} does hold back. A mode doesn't tell them from a compare-and-set, so they have its row: also on
     * the weak side, an outcome that the JMM allows and HotSpot doesn't give.
     */
    static final Mapping HOTSPOT_AARCH64 = new Mapping(
            "AArch64 (HotSpot)",
            "OpenJDK 21 src/hotspot/cpu/aarch64/aarch64.ad, macroAssembler_aarch64.cpp",
            modes(P, P, new Access(N, Kind.ACQUIRE, N), P, new Access(N, Kind.ACQUIRE, N)),
            modes(P, P, P, new Access(N, Kind.BY_BARRIER, N), new Access(N, Kind.RELEASE, N)),
            modes(
                    new Rmw(N, false, false, N),
                    new Rmw(N, false, false, N),
                    new Rmw(N, Kind.BY_BARRIER, false, N, false),
                    new Rmw(N, false, true, N),
                    new Rmw(N, true, true, N)),
            // releaseFence is LoadStore|StoreStore, which HotSpot's membar() emits as a full DMB ISH.
            fences(Barrier.FULL, Barrier.LOAD, Barrier.FULL, Barrier.LOAD, Barrier.STORE_STORE),
            Barrier.STORE_STORE,
            false,
            N,
            N);

    /**
     * {@link #HOTSPOT_AARCH64} on a CPU with ARMv8.1's atomic instructions, which HotSpot uses if it finds them
     * ({@code UseLSE}): a volatile read-modify-write is one instruction that acquires and releases ({@code CASAL},
     * {@code SWPAL}, {@code LDADDAL}), whose store comes before everything after it, as well as its load
     * ({@code aarch64hwreqs.cat}: {@code [range([A]; amo; [L])]; po}). Nothing else differs, so what this allows,
     * the exclusives allow too. Monitors are as there: weaker than {@code CASAL} makes them.
     */
    static final Mapping HOTSPOT_AARCH64_LSE = new Mapping(
            "AArch64 with LSE atomics (HotSpot)",
            HOTSPOT_AARCH64.source,
            HOTSPOT_AARCH64.loads,
            HOTSPOT_AARCH64.stores,
            modes(
                    new Rmw(N, false, false, N),
                    new Rmw(N, false, false, N),
                    new Rmw(N, Kind.BY_BARRIER, false, N, false),
                    new Rmw(N, false, true, N),
                    new Rmw(N, Kind.ACQUIRE, true, N, true)),
            HOTSPOT_AARCH64.fences,
            HOTSPOT_AARCH64.constructorEnd,
            false,
            N,
            N);

    /**
     * HotSpot on ARMv7 (JDK 21): {@code src/hotspot/cpu/arm/arm.ad} and {@code macroAssembler_arm.cpp}. No acquire or
     * release instructions: every {@code MemBar} is a {@code DMB ISH} but StoreStore's {@code DMB ISHST}. The port
     * isn't multi-copy atomic but doesn't set {@code support_IRIW_for_not_multiple_copy_atomic_cpu}
     * ({@code globalDefinitions.hpp}: only PPC64 does), so the full barrier follows a volatile store, as on a
     * multi-copy-atomic CPU. A monitor's enter has a full barrier after its exclusive pair, and its exit one before and
     * one after ({@code cas_for_lock_acquire}, {@code cas_for_lock_release}); the one after the exit orders nothing that
     * the one before it doesn't, but for the lock's own word.
     */
    static final Mapping HOTSPOT_ARM32 = new Mapping(
            "ARMv7 (HotSpot)",
            "OpenJDK 21 src/hotspot/cpu/arm/arm.ad, share/gc/shared/c2/barrierSetC2.cpp (C2AccessFence)",
            modes(P, P, new Access(N, Kind.PLAIN, Barrier.FULL), P, new Access(N, Kind.PLAIN, Barrier.FULL)),
            modes(P, P, P, new Access(Barrier.FULL, Kind.PLAIN, N), new Access(Barrier.FULL, Kind.PLAIN, Barrier.FULL)),
            modes(
                    new Rmw(N, false, false, N),
                    new Rmw(N, false, false, N),
                    new Rmw(N, false, false, Barrier.FULL),
                    new Rmw(Barrier.FULL, false, false, N),
                    new Rmw(Barrier.FULL, false, false, Barrier.FULL)),
            fences(Barrier.FULL, Barrier.FULL, Barrier.FULL, Barrier.FULL, Barrier.STORE_STORE),
            Barrier.STORE_STORE,
            false,
            Barrier.FULL,
            Barrier.FULL);

    /**
     * HotSpot on PPC64 (JDK 21), big- or little-endian. The one port with {@code
     * support_IRIW_for_not_multiple_copy_atomic_cpu} ({@code share/utilities/globalDefinitions.hpp}), so C2 puts the
     * full barrier ({@code MemBarVolatile}) <em>before a volatile load</em> and none after a volatile store
     * ({@code share/gc/shared/c2/barrierSetC2.cpp}, {@code C2AccessFence}); a volatile read-modify-write has it before
     * too. {@code cpu/ppc/macroAssembler_ppc.inline.hpp}: {@code membar(bits)} is {@code sync} if the bits include
     * StoreLoad, else {@code lwsync}, so {@code MemBarRelease} and every fence but {@code fullFence} are {@code lwsync}.
     * {@code cpu/ppc/ppc.ad}: {@code MemBarAcquire} emits nothing ({@code unnecessary_membar_acquire}); an acquiring
     * load is {@code lwz; twi; isync} ({@code loadI_ac}) and an acquiring read-modify-write ends with {@code isync},
     * both {@link Barrier#ISYNC}, which isn't cumulative. {@code LoadFence} ({@code acquireFence}) is {@code lwsync}.
     * (A release-mode {@code getAndAdd} or {@code getAndSet} ends with {@code isync} too; modelled without it, on the
     * weak side.) {@code share/opto/parse1.cpp}: a constructor that wrote a final, or (with
     * the IRIW flag) a volatile, ends with {@code MemBarRelease}. Monitor exit releases ({@code lwsync} in
     * {@code FastUnlock}); the {@code isync} after its enter orders no more than taking what was released does.
     */
    static final Mapping HOTSPOT_PPC64 = new Mapping(
            "POWER (HotSpot PPC64)",
            "OpenJDK 21 share/gc/shared/c2/barrierSetC2.cpp, share/opto/parse1.cpp, cpu/ppc/macroAssembler_ppc.inline.hpp,"
                    + " cpu/ppc/ppc.ad",
            modes(
                    P,
                    P,
                    new Access(N, Kind.PLAIN, Barrier.ISYNC),
                    P,
                    new Access(Barrier.FULL, Kind.PLAIN, Barrier.ISYNC)),
            modes(
                    P,
                    P,
                    P,
                    new Access(Barrier.LIGHTWEIGHT, Kind.PLAIN, N),
                    new Access(Barrier.LIGHTWEIGHT, Kind.PLAIN, N)),
            modes(
                    new Rmw(N, false, false, N),
                    new Rmw(N, false, false, N),
                    new Rmw(N, false, false, Barrier.ISYNC),
                    new Rmw(Barrier.LIGHTWEIGHT, false, false, N),
                    new Rmw(Barrier.FULL, false, false, Barrier.ISYNC)),
            fences(Barrier.FULL, Barrier.LIGHTWEIGHT, Barrier.LIGHTWEIGHT, Barrier.LIGHTWEIGHT, Barrier.LIGHTWEIGHT),
            Barrier.LIGHTWEIGHT,
            true,
            N,
            Barrier.LIGHTWEIGHT);
}
