package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jdk.Interned;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@code String.intern()} puts strings in the host JVM's table, which outlives the run: whether a string made in the run was
 * its own {@code intern()} went by whether an earlier run had interned an equal one, so one schedule had two outcomes.
 */
@Tag("reproducer")
class InternedTest {
    @Test
    void aRunDoesNotSeeWhatAnEarlierOneInterned() {
        Scenario s = Scenario.of(Interned.class, "own");
        String first = s.run(Oracle.usual()).label();
        assertEquals(first, s.run(Oracle.usual()).label());
        assertEquals("false false", first); // On a JVM, true for the first.
    }

    @Test
    void equalStringsAndLiteralsAreOneObject() {
        assertEquals("true true true true", Scenario.of(Interned.class, "equalOnes").run(Oracle.usual()).label());
    }

    @Test
    void norDoesASearch() {
        for (Reduction r : new Reduction[] {Reduction.NONE, Reduction.NEEDED_DEPARTURES}) {
            assertEquals(
                    Set.of("false false"),
                    Scenario.of(Interned.class, "two").search().bound(2).reduction(r).run().outcomes().keySet(),
                    r.toString());
        }
    }
}
