package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Thread.join() is one step of the machine's, in place of the JDK's loop. An interrupted joiner's step didn't name the
 * end of the other thread, so a search never tried whether that came first. The judge is the JDK's own body, stepped
 * ({@code -Dinterp.stepJoin=true}): the same outcomes, in up to 32 times the runs.
 */
class JoinsTest {
    @Test
    void joinHasTheOutcomesOfTheJdksOwnBody() {
        Map<String, String> expected = new TreeMap<>(), found = new TreeMap<>();
        expected.put("interruptedBefore", "returned interrupted | threw | threw alive");
        expected.put("byAThird", "returned interrupted, 1 | returned, 1 | threw alive, 0 | threw alive, 1 | threw, 1");
        expected.put("byTheJoined", "returned interrupted, 2 | threw alive, 1 | threw alive, 2 | threw, 2");
        expected.put("threeInARow", "returned interrupted, returned interrupted, returned interrupted | returned interrupted, returned interrupted, threw | returned interrupted, returned interrupted, threw alive | returned, returned interrupted, returned interrupted | returned, returned interrupted, threw | returned, returned interrupted, threw alive | returned, returned, returned interrupted | returned, returned, threw | returned, returned, threw alive | threw alive, returned, returned | threw, returned, returned");
        expected.put("twoJoiners", "returned, returned | returned, returned interrupted | returned, threw | returned, threw alive");
        expected.put("oneJoinsAnother", "returned interrupted, 1 | threw alive, 1 | threw, 1");
        expected.put("notYetStarted", "returned interrupted | threw | threw alive");
        for (String program : expected.keySet()) {
            Referee.Search s = new Referee(Platform.sequential(), PlainTest.SOURCE).search("probe.grid.Joins#" + program, 5_000);
            assertTrue(s.exhaustive(), program);
            found.put(program, String.join(" | ", new TreeSet<>(s.outcomes().keySet())));
        }
        assertEquals(expected, found);
    }
}
