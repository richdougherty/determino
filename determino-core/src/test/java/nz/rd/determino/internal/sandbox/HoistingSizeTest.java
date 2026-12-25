package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.LoadedAnew;
import nz.rd.determino.MachineRuns;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** What a run keeps for {@code hoistedReads} of the elements it reads. */
class HoistingSizeTest {
    private static int kept(String arrays) {
        int[] kept = {-1};
        Outcome o = MachineRuns.run(
                Scenario.of(LoadedAnew.class, "manyArrays", arrays), c -> kept[0] = Machine.of(c).compiler.keptForHoisting());
        assertEquals(arrays, o.label());
        return kept[0];
    }

    /** One entry was kept for each array read, with the array: 100,000 arrays of 2,000 took all the memory. */
    @Tag("reproducer")
    @Test
    void doesNotGrowWithTheArraysRead() {
        int few = kept("10");
        assertTrue(few > 0, "something is kept: else this measures nothing");
        assertEquals(few, kept("1000"));
    }
}
