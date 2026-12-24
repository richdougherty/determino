package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.spin.WriteSpins;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A spin that writes the same value every time round ({@code while (!ready) waiting = true;}) is waiting: a write of
 * what the location holds, when the last write to it was the thread's own, is no change for spin detection. It stays
 * a write for the memory models (buffers, coherence, what a volatile write publishes). A loop that writes something
 * different each time round, or whose write follows another thread's, is not waiting.
 */
class WriteSpinTest {
    private static final String[] SPINS = {"volatileFlag", "plainFlag", "instanceField", "constant", "sameRef", "readBack", "intArray",
            "refArray", "atomicSet", "lazySet", "atomicRefLazySet", "atomicArraySet", "setOpaque", "setRelease", "setVolatile", "arrayRelease",
            "unsafePut", "unsafeOrdered", "twoWrites", "hinted"};
    private static final ModelSetup[] MODELS = {ModelSetup.of(MemoryModel.SEQUENTIAL), ModelSetup.of(MemoryModel.X86_64),
            ModelSetup.of(MemoryModel.ARM64), ModelSetup.of(MemoryModel.JMM), ModelSetup.typical(MemoryModel.X86_64), ModelSetup.typical(MemoryModel.ARM64)};

    private static Scenario spin(String how) {
        return Scenario.of(WriteSpins.class, "run", how).stepLimit(100_000);
    }

    @Test
    void aSpinThatRewritesTheSameValueStandsAside() {
        for (String how : SPINS) {
            for (ModelSetup model : MODELS) {
                for (long seed = 0; seed < 3; seed++) {
                    Outcome o = model.apply(spin(how)).run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
                    assertEquals("x", o.label(), how + " " + model + " seed " + seed + ": " + o.kind() + " " + o.detail());
                    if (seed == 0) {
                        assertTrue(o.steps() < 1_000, how + " " + model + ": " + o.steps() + " steps");
                    }
                }
            }
        }
    }

    @Test
    void aSpinThatRewritesTheSameValueCanBeSearched() {
        for (String how : SPINS) {
            for (ModelSetup model : MODELS) {
                SearchResult r = model.apply(spin(how)).explore(2, Reduction.NEEDED_DEPARTURES, 3_000);
                assertEquals(Set.of("x"), r.outcomes().keySet(), how + " " + model);
                assertTrue(r.complete(), how + " " + model + ": " + r.runs() + " runs");
            }
        }
    }

    /** Writes that differ each time round: working. It never stands aside, so no time passes, and it ends at the step limit. */
    @Test
    void aLoopThatWritesSomethingNewEachTimeNeverStandsAside() {
        for (String how : new String[] {"flip", "alternate", "flipElement", "flipAtomic"}) {
            for (ModelSetup model : MODELS) {
                Outcome o = model.apply(Scenario.of(WriteSpins.class, "endless", how).stepLimit(5_000)).run(Oracle.usual());
                assertEquals(Outcome.Kind.STEP_LIMIT, o.kind(), how + " " + model);
                assertEquals(0, o.virtualNanos(), how + " " + model + ": time passed, so the loop stood aside");
            }
        }
    }

    @Test
    void aRewriteAfterAnotherThreadsWriteIsAChange() {
        for (ModelSetup model : MODELS) {
            Scenario s = model.apply(Scenario.of(WriteSpins.class, "handshake").stepLimit(100_000));
            for (long seed = 0; seed < 3; seed++) {
                Outcome o = s.run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
                assertEquals("3", o.label(), model + " seed " + seed + ": " + o.kind());
            }
            SearchResult r = s.explore(2, Reduction.NEEDED_DEPARTURES, 3_000);
            assertEquals(Set.of("3"), r.outcomes().keySet(), model.toString());
        }
    }

    /** The rewrite that lands between the other thread's write and its read is found, under every model. */
    @Test
    void aRacingRewriteIsStillSearched() {
        for (ModelSetup model : MODELS) {
            SearchResult r = model.apply(Scenario.of(WriteSpins.class, "race").stepLimit(100_000))
                    .explore(2, Reduction.NEEDED_DEPARTURES, 3_000);
            assertEquals(Set.of("true", "false"), r.outcomes().keySet(), model.toString());
        }
    }

    /** A volatile flag rewritten while waiting still publishes what came before its first write. */
    @Test
    void aRewrittenVolatileStillPublishes() {
        for (ModelSetup model : MODELS) {
            SearchResult r = model.apply(Scenario.of(WriteSpins.class, "publish").stepLimit(100_000))
                    .explore(2, Reduction.NEEDED_DEPARTURES, 3_000);
            assertEquals(Set.of("42"), r.outcomes().keySet(), model.toString());
            assertTrue(r.complete(), model + ": " + r.runs() + " runs");
        }
    }
}
