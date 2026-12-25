package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * What the JDK's own code expects to find at start-up, where missing it made a program fail as if by its own fault
 * (a NullPointerException out of TimeZone, found from the library's side): all the system's properties as one
 * object, the zone data under java.home, and reads of ints from byte arrays.
 */
class StartUpTest {
    private static final String NOT_ON_WINDOWS = "the machine steps the JDK of the host, and the Windows JDK asks for natives of its own for files and sockets, which are not modelled yet";

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void theRunHasItsOwnTimeZone() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2)}) {
            Referee.Run r = new Referee(p, PlainTest.SOURCE).run("probe.Zone", Chooser.FIRST);
            assertEquals("UTC UTC", r.outcome(), "on " + p);
        }
    }

    /** A synchronized method takes its monitor however its frame came to be: a thread's run, a call by reflection. */
    @Test
    void aSynchronizedRunHoldsItsMonitor() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2)}) {
            Referee.Search s = new Referee(p, PlainTest.SOURCE).search("probe.SyncRun", 2_000);
            assertEquals(java.util.Set.of("woken, held"), s.outcomes().keySet(), "on " + p + ": " + s);
        }
    }
}
