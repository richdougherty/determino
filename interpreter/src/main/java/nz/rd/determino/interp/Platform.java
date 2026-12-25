package nz.rd.determino.interp;

/**
 * What a run pretends to be: a processor, a JVM (whose it is, which compiler made the code, the JDK's version) and an
 * operating system. Each part chooses one model of its layer: {@code cpu} the memory, {@code jit} the code of each
 * access, {@code os} files, clocks and sockets. A combination that has no model yet says so by name when the machine
 * is built, and never runs as something else.
 */
public record Platform(Arch arch, Vm vm, Tier tier, int jdk, Os os) {
    public enum Arch {
        SEQUENTIAL, X86_64, AARCH64, PPC64, WEAKEST,
        /**
         * 32-bit x86 and 32-bit ARM, HotSpot's ports: the 64-bit tables, with some accesses of a long or double as two
         * words (jit.TwoWords has the table). x86-32 is a port of JDK 21's HotSpot; JDK 25 has none.
         */
        X86_32, ARM32
    }

    public Platform {
        if (arch == Arch.X86_32 && vm == Vm.HOTSPOT && jdk >= 25) {
            throw new Unmodelled("HotSpot " + jdk + " on X86_32 (JDK 25 has no x86-32 port)");
        }
    }

    public enum Vm { HOTSPOT, OPENJ9 }

    public enum Tier { INTERPRETER, C1, C2 }

    public enum Os { LINUX, MACOS, WINDOWS }

    /** One access at a time, in one order: no processor, the reference every other platform is weaker than. */
    public static Platform sequential() {
        return new Platform(Arch.SEQUENTIAL, Vm.HOTSPOT, Tier.C2, 21, Os.LINUX);
    }

    /**
     * No processor and no JVM, from the other end: accesses are ordered only where Java's own words order them
     * (volatile, the access modes, atomics, monitors, start and join, the end of a constructor that set a final
     * field). What holds here holds on every platform modelled. See jit.JavaWords for what it is and is not.
     */
    public static Platform weakest() {
        return new Platform(Arch.WEAKEST, Vm.HOTSPOT, Tier.C2, 21, Os.LINUX);
    }

    public static Platform hotspot(Arch arch, Tier tier) {
        return new Platform(arch, Vm.HOTSPOT, tier, 21, Os.LINUX);
    }

    public Platform on(Os os) {
        return new Platform(arch, vm, tier, jdk, os);
    }

    @Override
    public String toString() {
        return arch == Arch.SEQUENTIAL ? "sequential" : arch == Arch.WEAKEST ? "weakest" : vm + " " + jdk + " " + tier + " " + arch + " " + os;
    }
}
