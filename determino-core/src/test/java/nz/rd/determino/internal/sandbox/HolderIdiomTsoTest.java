package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.dcl.LazyInit;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The holder idiom under X86_64 with the compiler layer (2026-12-typical): a thread that finds the holder class
 * initialised by another reads what the initialiser wrote. Before, only a thread that had waited for the
 * initialisation had a compiler barrier after the check; one that found it done could have its read of the
 * instance's field scheduled before the check, and see 0 (SoakTest, LazyInit HOLDER, seed 55).
 */
class HolderIdiomTsoTest {
    @Test
    void theHolderIdiomPublishesUnderX86() {
        Outcome o = Scenario.of(LazyInit.class, "race", "HOLDER")
                .memoryModel(MemoryModel.X86_64)
                .spuriousWakeups()
                .run(Oracle.random(55, 0.3));
        assertEquals("42 42", o.label());
    }
}
