package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/** When only daemon threads are left the JVM ends, and what a daemon would still have done isn't done. */
class DaemonsTest {
    private static final String THROWS = "throws T1: java.lang.IllegalStateException: from the daemon";

    private static Referee.Run run(String method) {
        return new Referee(Platform.sequential(), PlainTest.SOURCE).run("probe.life.Daemons#" + method, Chooser.FIRST);
    }

    private static Set<String> all(Platform p, String method) {
        Referee.Search s = new Referee(p, PlainTest.SOURCE).search("probe.life.Daemons#" + method, 1_000);
        assertTrue(s.exhaustive(), method + ": the search did not end");
        return s.outcomes().keySet();
    }

    @Test
    void theRunEndsWithItsLastThreadThatIsNoDaemon() {
        for (String method : new String[] {"goesRound", "waits"}) {
            Referee.Run r = run(method);
            assertEquals(Ending.RETURNED, r.ending(), method + ": " + r.outcome());
            assertEquals("returned", r.outcome());
        }
        assertEquals("true false", run("inherits").outcome());
    }

    @Test
    void aStuckThreadThatIsNoDaemonIsTold() {
        Referee.Run r = run("otherIsStuck");
        assertEquals(Ending.STUCK, r.ending());
        assertEquals("stuck: [T1 (a daemon) waits for an unpark, T2 waits for an unpark]", r.outcome());
    }

    /** The last thread's end comes before or after each thing a daemon does. */
    @Test
    void aSearchHasTheDaemonsWorkDoneAndNotDone() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)}) {
            assertEquals(Set.of("returned", THROWS), all(p, "throwsIfThereIsTime"), "on " + p);
            assertEquals(Set.of("returned", THROWS.replace("T1", "T2")), all(p, "anotherIsLast"), "on " + p);
        }
        assertEquals(Set.of("returned"), all(Platform.sequential(), "waits"));
    }
}
