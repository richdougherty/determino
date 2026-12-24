package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link Sandbox#platform}: the names a program probes, and one byte order across every route by which bytes and
 * wider values alias (a native-order view {@code VarHandle}, {@code Unsafe} on a {@code byte[]}, off-heap memory, a
 * buffer in native order).
 */
@Tag("reproducer")
class PlatformTest {
    private static String run(String method, Platform platform) {
        Scenario s = Scenario.of(examples.platform.Probe.class, method);
        if (platform != null) {
            s = s.platform(platform);
        }
        Outcome o = s.run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        return o.label();
    }

    @Test
    void namesAreThePlatforms() {
        assertEquals("Linux amd64 little 64 LITTLE_ENDIAN", run("names", null));
        assertEquals("AIX ppc64 big 64 BIG_ENDIAN", run("names", Platform.AIX_PPC64_OPENJ9));
        assertEquals("Linux ppc64le little 64 LITTLE_ENDIAN", run("names", Platform.LINUX_PPC64LE_HOTSPOT));
        assertEquals("Linux arm little 32 LITTLE_ENDIAN", run("names", Platform.LINUX_ARM32_HOTSPOT));
    }

    @Test
    void everyRouteAgreesOnLittleEndian() {
        assertEquals("4 4 1020304 4 1020304 5060708 13 4", run("firstBytes", null));
        assertEquals("4 4 1020304 4 1020304 5060708 13 4", run("firstBytes", Platform.LINUX_PPC64LE_HOTSPOT));
    }

    @Test
    void everyRouteAgreesOnBigEndian() {
        assertEquals("1 1 1020304 1 1020304 1020304 10 1", run("firstBytes", Platform.LINUX_S390X_HOTSPOT));
    }

    /** Netty's route to the unaligned flag, the host's java.nio.Bits read through sun.misc.Unsafe, gets the platform's. */
    @Test
    void bitsUnalignedIsThePlatforms() {
        assertEquals("true", run("bitsUnaligned", null));
        assertEquals("true", run("bitsUnaligned", Platform.LINUX_AARCH64_HOTSPOT));
        assertEquals("false", run("bitsUnaligned", Platform.LINUX_ARM32_HOTSPOT));
        assertEquals("false", run("bitsUnaligned", Platform.LINUX_RISCV64_HOTSPOT));
    }

    @Test
    void thePlatformSetsTheModelUnlessOneIsGiven() {
        Scenario s = Scenario.of(examples.platform.Probe.class, "names");
        assertEquals(MemoryModel.POWER, s.platform(Platform.AIX_PPC64_HOTSPOT).settings.memoryModel);
        assertEquals(
                MemoryModel.JMM,
                s.platform(Platform.AIX_PPC64_HOTSPOT).memoryModel(MemoryModel.JMM).settings.memoryModel);
        // In either order, as over an edition: it once took the platform's in silence.
        assertEquals(
                MemoryModel.JMM,
                s.memoryModel(MemoryModel.JMM).platform(Platform.AIX_PPC64_HOTSPOT).settings.memoryModel);
        // A platform given after another brings its own; and it stays over an edition's.
        assertEquals(
                MemoryModel.ARM64,
                s.platform(Platform.AIX_PPC64_HOTSPOT).platform(Platform.LINUX_AARCH64_HOTSPOT)
                        .edition(Edition.E2026_12_MINIMAL).settings.memoryModel);
    }

    /** A run says its platform, as it says every option: a replay without it warns, though the memory model is the same. */
    @Test
    void aScheduleSaysThePlatformItWasRecordedUnder() {
        Scenario power = Scenario.of(examples.platform.Probe.class, "names")
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.POWER);
        Scenario aix = power.platform(Platform.AIX_PPC64_OPENJ9);
        assertEquals("POWER 2026-12-minimal platform=aix-ppc64-openj9", aix.describe());
        Outcome o = aix.run(Oracle.usual());
        assertEquals(null, aix.optionsMismatch(o.schedule()));
        String mismatch = power.optionsMismatch(o.schedule());
        assertTrue(mismatch != null && mismatch.contains("platform=aix-ppc64-openj9"), mismatch);
        // By name, as every option.
        assertEquals("AIX ppc64 big 64 BIG_ENDIAN",
                Option.with(power, "platform=aix-ppc64-openj9").run(Oracle.usual()).label());
    }
}
