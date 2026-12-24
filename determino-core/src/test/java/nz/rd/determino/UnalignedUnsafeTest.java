package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.UnalignedLongs;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * Unaligned plain {@code Unsafe} long accesses into a {@code byte[]}, in loops hot enough for the host's JIT to tier up
 * inside one run, give the same outcome and the same schedule wherever the run falls in the process.
 */
class UnalignedUnsafeTest {

    private static void assertDeterministic(long seed, String method) {
        Scenario s = Scenario.of(UnalignedLongs.class, method);
        Outcome a = s.run(Oracle.random(seed, 0.3));
        Outcome b = s.run(Oracle.random(seed, 0.3));
        assertEquals(Outcome.Kind.FINISHED, a.kind(), a.label());
        assertEquals(a.label(), b.label());
        assertEquals(a.schedule(), b.schedule());
        assertEquals(a.label(), s.replay(a.schedule()).label(), "its schedule replays");
    }

    @Test
    void unalignedPlainLongReadsSurviveHostTierUp() {
        assertDeterministic(0, "scenario");
        assertDeterministic(1, "writes");
    }

    @Test
    void sameOutcomeAtEveryPositionInTheProcess() {
        Scenario s = Scenario.of(UnalignedLongs.class, "scenario");
        Outcome first = s.run(Oracle.random(0, 0.3));
        assertTrue(first.label().startsWith("sum "), first.label());
        for (int position = 2; position <= 4; position++) {
            Outcome again = s.run(Oracle.random(0, 0.3));
            assertEquals(first.label(), again.label(), "run " + position + " in this JVM differed from the first");
            assertEquals(first.schedule(), again.schedule(), "run " + position + " in this JVM took another schedule than the first");
        }
    }

    @Test
    void theSumIsTheHostsSum() {
        assertEquals(UnalignedLongs.scenario(), Scenario.of(UnalignedLongs.class, "scenario").run(Oracle.usual()).label());
        assertEquals(UnalignedLongs.writes(), Scenario.of(UnalignedLongs.class, "writes").run(Oracle.usual()).label());
    }
}
