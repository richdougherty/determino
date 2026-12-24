package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.Daemons;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A search finds the exceptions that kill a program's threads, also where the program's end or its own System.err could hide them. */
@Tag("reproducer")
class UncleanEndsTest {
    /** Was: complete and clean, by either reduction, though 40 of 300 random runs hit the exception. */
    @Test
    void aDaemonsFailureBeforeTheProgramEndsIsFound() {
        Scenario s = Scenario.of(Daemons.class, "failsWhenBHasGone");
        SearchResult all = s.search().bound(2).reduction(Reduction.NONE).run();
        assertFalse(all.clean());
        for (SearchResult r : new SearchResult[] {s.search().bound(2).run(), s.search().bound(3).run(), s.search().run()}) {
            assertTrue(r.complete(), r.summary());
            assertFalse(r.clean(), r.summary());
            assertEquals(all.outcomes().keySet(), r.outcomes().keySet());
        }
    }

    /** Was: one outcome, and clean, as the runs differ in nothing printed and the first had no exception. */
    @Test
    void anExceptionTheProgramHidesIsAnOutcomeOfItsOwn() {
        SearchResult r = Scenario.of(Daemons.class, "failsUnseen").search().bound(2).run();
        assertFalse(r.clean());
        assertEquals(Set.of("", " [uncaught java.lang.IllegalStateException: saw 0]"), r.outcomes().keySet());
    }
}
