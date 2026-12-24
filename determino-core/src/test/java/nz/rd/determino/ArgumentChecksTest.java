package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** Settings that can't be are refused where they are given, saying which: not taken in silence, nor a bare failure in a run. */
@Tag("reproducer")
class ArgumentChecksTest {
    private static final Scenario S = Scenario.main(examples.RacyCounter.class);

    private static void refused(String saying, Executable setting) {
        RuntimeException e = assertThrows(RuntimeException.class, setting);
        assertTrue(e.getMessage() != null && e.getMessage().contains(saying), saying + ": " + e);
    }

    @Test
    void numbersOutOfRange() {
        refused("gc probability -1.0", () -> S.gc(-1)); // The machine's own word for no collector.
        refused("snapshots every PT0S", () -> S.snapshots(Path.of("s.log"), Duration.ZERO));
        refused("snapshots every PT-1S", () -> S.snapshots(Path.of("s.log"), Duration.ofSeconds(-1)));
    }

    @Test
    void nulls() {
        refused("network latency", () -> S.networkLatency(null, Duration.ZERO));
        refused("disk writeback", () -> S.diskWriteback(null));
        refused("networkInterfaces", () -> S.networkInterfaces(null));
        refused("property", () -> S.property(null, "x"));
        refused("property a.b", () -> S.property("a.b", null));
        refused("env", () -> S.env(null, "x"));
        refused("env HOME", () -> S.env("HOME", null));
        refused("reduction", () -> S.explore(1, null));
    }

    /** A long time in whole milliseconds is one, though its nanoseconds don't fit a long. */
    @Test
    void aLatencyOfCenturies() {
        Scenario s = S.edition(Edition.E2026_12_MINIMAL).networkLatency(Duration.ZERO, Duration.ofDays(200_000));
        assertEquals("SEQUENTIAL 2026-12-minimal networkLatency=0ms,17280000000000ms", s.describe());
    }

    /** What isn't trapped can't be reported either: a policy that asked was one that never spoke. */
    @Test
    void aRealIoPolicyOnWhatIsNotTrapped() {
        refused("CLOCK is not trapped", () -> new RealIo(Set.of(RealIo.Kind.CLOCK), Set.of(), List.of()));
        refused("CLOCK is not trapped", () -> new RealIo(Set.of(), Set.of(RealIo.Kind.CLOCK), List.of()));
    }
}
