package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jmm.ManyPromises;
import java.util.stream.LongStream;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Runs that guess what a read will see (load buffering) and are discarded when the guess doesn't come true. */
class DiscardedRunsTest {
    /**
     * Of a program that reads hundreds of fields, enough random runs guess nothing to be of use. When each read had
     * the same chance, all of them were discarded, so that random runs of a long program found nothing.
     */
    @Test
    @Tag("reproducer")
    void aLongProgramKeepsManyOfItsRandomRuns() {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM}) {
            long kept = LongStream.range(0, 40)
                    .mapToObj(seed -> Scenario.of(ManyPromises.class, "many").memoryModel(model).run(Oracle.random(seed, 0.03)))
                    .filter(o -> o.kind() != Outcome.Kind.PRUNED)
                    .peek(o -> assertEquals("full 0", o.label()))
                    .count();
            assertTrue(kept >= 6, model + " kept " + kept + " of 40");
        }
    }

    /** Once a guess hasn't come true for long, the run ends: nobody waits for it, and nobody goes on to the step limit. */
    @ParameterizedTest
    @EnumSource(value = MemoryModel.class, names = "SEQUENTIAL", mode = EnumSource.Mode.EXCLUDE)
    @Tag("reproducer")
    void aGuessThatDoesNotComeTrueEndsTheRunSoon(MemoryModel model) {
        Outcome o = Scenario.of(ManyPromises.class, "worksOnWhatItRead")
                .memoryModel(model)
                .loadBuffering()
                .stepLimit(100_000)
                .run(new Oracle() {
                    @Override
                    public int next(Choice.Next c) {
                        return 0;
                    }

                    @Override
                    public int resolve(Choice.Resolve c) {
                        return c.what().startsWith("read of") && c.options().get(1).endsWith("not written yet") ? 1 : 0;
                    }
                });
        assertEquals(Outcome.Kind.PRUNED, o.kind(), o::toString);
        assertTrue(o.steps() > 10_000 && o.steps() < 50_000, "steps " + o.steps());
    }
}
