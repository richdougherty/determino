package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/** PCT over agents: threads, and a store buffer, whose low priority is a store delayed for long. */
class PctTest {
    private static Set<String> pct(Scenario s, int depth, long steps, int runs) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < runs; seed++) {
            Outcome o = s.run(Oracle.pct(seed, depth, steps));
            seen.add(o.label());
            // Every run replays from its departures, however PCT chose them.
            assertTrue(o.label().equals(s.replay(o.schedule()).label()), o.schedule().text());
        }
        return seen;
    }

    @Test
    void findsTheLostUpdate() {
        Set<String> seen = pct(Scenario.main(examples.RacyCounter.class), 2, 1_000, 40);
        assertTrue(seen.stream().anyMatch(o -> Integer.parseInt(o) < 200), seen.toString());
    }

    @Test
    void aLowPriorityBufferIsADelayedStore() {
        // Depth 2: a thread that ends lets its own stores through, so the second thread has to come before that.
        Set<String> seen = pct(Scenario.main(examples.StoreBuffering.class).memoryModel(MemoryModel.X86_64), 2, 50, 60);
        assertTrue(seen.contains("0 0"), seen.toString());
        Set<String> sc = pct(Scenario.main(examples.StoreBuffering.class), 3, 50, 60);
        assertTrue(!sc.contains("0 0"), sc.toString());
    }
}
