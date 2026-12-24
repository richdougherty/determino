package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A field's handles are made once for a program's classes, not once a run: runs on reused classes find them on the
 * loader. Before, each run made a handle for every field it touched, and adapted it on every access (a third of
 * what a litmus run allocated).
 */
class FieldAccessesKeptTest {
    @Test
    void aSearchMakesEachFieldsHandlesOncePerLoaderNotOncePerRun() {
        long before = Memory.ACCESSES_MADE.sum();
        SearchResult r = Scenario.of(Litmus.class, "SB")
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.X86_64)
                .search()
                .bound(2)
                .reduction(Reduction.NEEDED_DEPARTURES)
                .run();
        long made = Memory.ACCESSES_MADE.sum() - before;
        assertTrue(r.runs() >= 50, "too few runs to tell: " + r.runs());
        // A handful of fields, on the few loaders a single-threaded search keeps: far fewer than one each per run.
        assertTrue(made < r.runs(), made + " handles made in " + r.runs() + " runs");
    }
}
