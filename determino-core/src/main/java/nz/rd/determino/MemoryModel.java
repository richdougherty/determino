package nz.rd.determino;

/**
 * Which values a run's reads may see: the memory model a {@link Scenario} or {@link Cluster} runs under
 * ({@link Sandbox#memoryModel}). Each is a CPU or a specification, as it is defined; what a JIT compiler adds on top
 * (reads kept in registers, stores and loads reordered, locks coarsened and elided) is a set of options
 * ({@link Sandbox#compilerReorderings}), which {@link Edition} turns on or leaves off. Unset, the model is the one
 * the sandbox's {@link Edition} names ({@link Edition#defaultModel()}).
 */
public enum MemoryModel {
    /** Sequential consistency: every read sees the latest write to its location. */
    SEQUENTIAL,
    /**
     * x86_64 (total store order): a thread's stores wait in its own buffer, so a later load may pass an earlier store.
     * The CPU alone, as if the JIT kept program order; with {@link Sandbox#compilerReorderings} and
     * {@link Sandbox#loadBuffering} (as {@link Edition#E2026_12_TYPICAL} has them), what OpenJDK's HotSpot JIT
     * compiles for it: every outcome that gives, a production JVM on x86_64 can give. 32-bit x86 isn't modelled.
     */
    X86_64,
    /**
     * AArch64 (ARM servers, Apple silicon): loads and stores to different locations may be reordered unless a
     * dependency, an acquire or release, or a fence orders them. Multi-copy atomic. The CPU, as if the JIT kept
     * program order besides what its barriers allow; with {@link Sandbox#compilerReorderings}, as OpenJDK's HotSpot
     * JIT compiles for it.
     */
    ARM64,
    /**
     * The Java memory model's letter: a plain read may return any write that nothing forces it past. The letter is
     * for the program's code: reads of a JDK class brought inside ({@link Sandbox#treat}) keep dependency
     * ordering, which the JDK's lock-free classes are written for. With {@link Sandbox#dependencyOrdering()} for the
     * program's classes too, a read through a reference sees at least what the write that published the reference
     * had seen (what every JVM gives, and the letter doesn't promise). The typical and maximal editions turn that on:
     * for the letter, use {@link Edition#E2026_12_MINIMAL}.
     */
    JMM,
    /**
     * 32-bit ARM (ARMv7-A), as OpenJDK's 32-bit ARM port compiles for it: not multi-copy atomic, like POWER. Besides
     * what {@link #ARM64} allows, a write may reach one thread before another, so two readers may see two writes in
     * opposite orders even with dependencies or ordered reads (IRIW), and a dependency alone doesn't carry a write
     * on to a third thread (WRC); a {@code DMB} barrier (every fence, every volatile, acquire and release access:
     * ARMv7 has no acquire or release instructions) does. The CPU, as if the JIT kept program order. With
     * {@link Sandbox#wordTearing}, a 32-bit JVM's plain {@code long} and {@code double} too.
     */
    ARM32,
    /**
     * IBM POWER (ppc64le Linux, ppc64 AIX), as OpenJDK's PPC64 port compiles for it. <b>Experimental</b>: checked
     * against the published litmus verdicts and herd7's in {@code LitmusTest}, not against real hardware. Not
     * multi-copy atomic, as {@link #ARM32}, with two barriers: {@code sync} (full, sequentially consistent with other
     * {@code sync}s) and {@code lwsync} (every order but store-load, cumulative, and not sequentially consistent: SB
     * and IRIW stay allowed across it). HotSpot's mapping differs from every other port's: the full barrier goes
     * <em>before a volatile load</em> and none follows a volatile store, acquire and release accesses and every
     * {@code VarHandle} fence but {@code fullFence} are {@code lwsync}. So IRIW with acquire reads, and SB with a
     * release fence or with a volatile store then an acquire load, are allowed here and not on {@link #ARM64} or
     * {@link #ARM32}. The CPU, as if the JIT kept program order.
     */
    POWER;

    /** The system property that names the model for a whole build, under an explicit one: {@code -Ddetermino.memoryModel=arm64}. */
    public static final String PROPERTY = nz.rd.determino.internal.engine.SystemProperties.MEMORY_MODEL;

    /** The model's name on a command line: {@code x86-64}, {@code sequential}. */
    String flag() {
        return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }

    /** The model a command line or property names ({@link #flag()}, any case, {@code _} or {@code -}: {@code x86_64}, {@code x86-64}). */
    public static MemoryModel named(String flag) {
        for (MemoryModel m : values()) {
            if (m.flag().equalsIgnoreCase(flag.trim().replace('_', '-'))) {
                return m;
            }
        }
        throw new IllegalArgumentException("no memory model " + flag + ": one of "
                + java.util.Arrays.stream(values()).map(MemoryModel::flag).toList());
    }

    /** The model {@link #PROPERTY} names, or null if it isn't set. */
    static MemoryModel fromProperty() {
        String p = nz.rd.determino.internal.engine.SystemProperties.text(PROPERTY);
        if (p == null) {
            return null;
        }
        try {
            return named(p);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(PROPERTY + "=" + p + ": one of "
                    + java.util.Arrays.stream(values()).map(MemoryModel::flag).toList());
        }
    }
}
