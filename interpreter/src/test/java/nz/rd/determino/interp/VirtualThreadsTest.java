package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/**
 * Virtual threads (probe.life.Virtuals). The machine runs them as a JVM without continuations does, each on a thread of
 * its own; that a JVM has few carriers for many, and may run out of them, it doesn't show.
 */
class VirtualThreadsTest {
    @Test
    void asOnAJvm() {
        String real = (String) probe.life.Virtuals.all();
        assertEquals(real, new Referee(Platform.sequential(), PlainTest.SOURCE).run("probe.life.Virtuals#all", Chooser.FIRST).outcome());
    }

    @Test
    void aSearchFindsTheirRace() {
        assertEquals(Set.of("1", "2"), all("lost"));
        assertEquals(Set.of("returned"), all("left"));
    }

    private static Set<String> all(String method) {
        Referee.Search s = new Referee(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2), PlainTest.SOURCE).search("probe.life.Virtuals#" + method, 5_000);
        assertTrue(s.exhaustive(), method + ": the search did not end");
        return s.outcomes().keySet();
    }
}
