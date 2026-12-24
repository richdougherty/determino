package nz.rd.determino.litmus;

import static nz.rd.determino.Script.on;
import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.litmus.SeenOnMachines;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.Script;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Outcomes that a real machine gave and a search didn't find, each driven to by a {@link Script}: one run shows that the
 * model has the outcome, however many departures away it is.
 */
class SeenOnMachinesTest {
    /** Seven departures: a search of 140,000 runs, six deep, didn't come to it. */
    @Test
    @Tag("reproducer")
    void atomicsMaySeeTheSecondOfTwoStoresAndNotTheFirst() {
        String early = "visible before 1 later write(s)";
        Script script = new Script()
                .choose("stores", on("SeenOnMachines.x"), early) // x = 2 before y = 2.
                .choose("atomics", on("SeenOnMachines.x"), early) // And what the atomics write between the two.
                .choose("atomics", on("SeenOnMachines.o0"), early)
                .choose("atomics", on("SeenOnMachines.x"), early)
                .choose("atomics", on("SeenOnMachines.o1"), early)
                .choose("atomics", on("SeenOnMachines.y"), "right after 0") // So y is still 0 here.
                .runToEnd("stores")
                .runToEnd("atomics");
        assertEquals(
                "2 0 0 0 1 2",
                Scenario.of(SeenOnMachines.class, "atomicsBetweenTwoStores")
                        .edition(Edition.E2026_12_TYPICAL)
                        .memoryModel(MemoryModel.ARM64)
                        .run(script)
                        .label());
        script.assertFinished();
    }
}
