package nz.rd.determino;

import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The machine a run pretends to be, as code that probes it sees it: the answers libraries ask for before choosing a
 * code path ({@link Sandbox#platform}). <b>Experimental.</b>
 *
 * <p>Netty's {@code PlatformDependent}, JCTools' {@code UnsafeAccess} and the JDK's own fallbacks choose between whole
 * implementations on these: the operating system and CPU names ({@code os.name}, {@code os.arch}), the JVM's name and
 * vendor, the byte order ({@code ByteOrder.nativeOrder()}, {@code sun.cpu.endian}), the data model, whether unaligned
 * access is allowed. Without one, every run is Linux on amd64, little-endian, and only the x86 paths ever run. A
 * platform also names its CPU's {@link MemoryModel}.
 *
 * <p>Byte order is more than the answer to {@code nativeOrder()}: every route by which bytes and wider values alias
 * agrees with it. {@code Unsafe} and {@code VarHandle} accesses to {@code byte[]} wider than a byte, and off-heap
 * memory read and written wider than a byte, are laid out most significant byte first on a big-endian platform, as on
 * the real machine; a direct buffer in its default (big-endian) order then reads back as {@code Unsafe} wrote it.
 *
 * @param name a short name for messages and the command line ({@code linux-ppc64le-hotspot})
 * @param osName {@code os.name}
 * @param osArch {@code os.arch}
 * @param dataModel {@code sun.arch.data.model}: 64 or 32
 * @param byteOrder {@code ByteOrder.nativeOrder()}, {@code sun.cpu.endian}, and the layout of wide accesses to bytes
 * @param unalignedAccess what {@code jdk.internal.misc.Unsafe.unalignedAccess()} answers (HotSpot's
 *     {@code UseUnalignedAccesses}): true on x86, AArch64, PPC64 and s390x, false on ARMv7 and RISC-V
 * @param vmName {@code java.vm.name}, or null to keep the host JVM's
 * @param vmVendor {@code java.vm.vendor} and {@code java.vendor}, or null to keep the host JVM's
 * @param memoryModel the CPU's model, which {@link Sandbox#platform} sets; a later {@link Sandbox#memoryModel} wins
 */
public record Platform(
        String name,
        String osName,
        String osArch,
        int dataModel,
        ByteOrder byteOrder,
        boolean unalignedAccess,
        String vmName,
        String vmVendor,
        MemoryModel memoryModel) {

    /** What every run is without a platform: Linux on x86_64, HotSpot. */
    public static final Platform LINUX_X86_64_HOTSPOT = new Platform(
            "linux-x86-64-hotspot",
            "Linux",
            "amd64",
            64,
            ByteOrder.LITTLE_ENDIAN,
            true,
            null,
            null,
            MemoryModel.X86_64);
    /** Linux on AArch64 (Graviton, Ampere), HotSpot. */
    public static final Platform LINUX_AARCH64_HOTSPOT = new Platform(
            "linux-aarch64-hotspot",
            "Linux",
            "aarch64",
            64,
            ByteOrder.LITTLE_ENDIAN,
            true,
            null,
            null,
            MemoryModel.ARM64);
    /** Linux on 32-bit ARM (ARMv7), HotSpot: a 32-bit JVM, no unaligned access. */
    public static final Platform LINUX_ARM32_HOTSPOT = new Platform(
            "linux-arm32-hotspot", "Linux", "arm", 32, ByteOrder.LITTLE_ENDIAN, false, null, null, MemoryModel.ARM32);
    /** Linux on little-endian POWER (POWER8 and later), HotSpot. */
    public static final Platform LINUX_PPC64LE_HOTSPOT = new Platform(
            "linux-ppc64le-hotspot",
            "Linux",
            "ppc64le",
            64,
            ByteOrder.LITTLE_ENDIAN,
            true,
            null,
            null,
            MemoryModel.POWER);
    /** AIX on POWER, big-endian, HotSpot (SAP's port, in OpenJDK). */
    public static final Platform AIX_PPC64_HOTSPOT = new Platform(
            "aix-ppc64-hotspot", "AIX", "ppc64", 64, ByteOrder.BIG_ENDIAN, true, null, null, MemoryModel.POWER);
    /**
     * AIX on POWER, big-endian, as IBM Semeru (OpenJ9) names itself. Only the names are OpenJ9's: its barrier
     * placement on POWER isn't researched yet, so the model is HotSpot's mapping.
     */
    public static final Platform AIX_PPC64_OPENJ9 = new Platform(
            "aix-ppc64-openj9",
            "AIX",
            "ppc64",
            64,
            ByteOrder.BIG_ENDIAN,
            true,
            "Eclipse OpenJ9 VM",
            "IBM Corporation",
            MemoryModel.POWER);
    /** Linux on IBM Z, big-endian, HotSpot. Total store order, as x86_64. */
    public static final Platform LINUX_S390X_HOTSPOT = new Platform(
            "linux-s390x-hotspot", "Linux", "s390x", 64, ByteOrder.BIG_ENDIAN, true, null, null, MemoryModel.X86_64);
    /**
     * Linux on RISC-V, HotSpot, without unaligned access. RVWMO has no model of its own yet: the CPU is
     * {@link MemoryModel#ARM64}'s, which the same paper defines and which is multi-copy atomic too, with AArch64's
     * mapping, not the RISC-V port's fences.
     */
    public static final Platform LINUX_RISCV64_HOTSPOT = new Platform(
            "linux-riscv64-hotspot",
            "Linux",
            "riscv64",
            64,
            ByteOrder.LITTLE_ENDIAN,
            false,
            null,
            null,
            MemoryModel.ARM64);

    /** The system property that names the platform for a whole build: {@code -Ddetermino.platform=aix-ppc64-openj9}. */
    public static final String PROPERTY = nz.rd.determino.internal.engine.SystemProperties.PLATFORM;

    /** Every preset, by name. */
    public static Map<String, Platform> presets() {
        Map<String, Platform> m = new LinkedHashMap<>();
        for (Platform p : new Platform[] {
            LINUX_X86_64_HOTSPOT,
            LINUX_AARCH64_HOTSPOT,
            LINUX_ARM32_HOTSPOT,
            LINUX_PPC64LE_HOTSPOT,
            AIX_PPC64_HOTSPOT,
            AIX_PPC64_OPENJ9,
            LINUX_S390X_HOTSPOT,
            LINUX_RISCV64_HOTSPOT
        }) {
            m.put(p.name(), p);
        }
        return m;
    }

    /** The preset of that name. */
    public static Platform named(String name) {
        Platform p =
                presets().get(name.trim().toLowerCase(java.util.Locale.ROOT).replace('_', '-'));
        if (p == null) {
            throw new IllegalArgumentException(
                    "no platform " + name + ": one of " + presets().keySet());
        }
        return p;
    }

    /** Whether the bytes of a wide value are laid out most significant first. */
    public boolean bigEndian() {
        return byteOrder == ByteOrder.BIG_ENDIAN;
    }

    /** The system properties it sets, over the run's base ones. */
    public Map<String, String> properties() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("os.name", osName);
        p.put("os.arch", osArch);
        p.put("sun.arch.data.model", String.valueOf(dataModel));
        p.put("sun.cpu.endian", bigEndian() ? "big" : "little");
        if (vmName != null) {
            p.put("java.vm.name", vmName);
        }
        if (vmVendor != null) {
            p.put("java.vm.vendor", vmVendor);
            p.put("java.vendor", vmVendor);
        }
        return p;
    }
}
