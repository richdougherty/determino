package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.HashesByReflection;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** {@code hashCode()} by {@code Method.invoke} or a method handle is the run's: it was the host's, another in each run. */
class HashesByReflectionTest {
    @Test
    void theyAreWhatTheCallGivesInEveryRun() throws Throwable {
        assertTrue(HashesByReflection.hashes().startsWith("the same"));
        for (Edition edition : new Edition[] {Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL}) {
            Scenario scenario = Scenario.of(HashesByReflection.class, "hashes").edition(edition);
            String first = scenario.run(Oracle.usual()).label();
            assertTrue(first.startsWith("the same"), first);
            assertEquals(first, scenario.run(Oracle.usual()).label());
        }
    }
}
