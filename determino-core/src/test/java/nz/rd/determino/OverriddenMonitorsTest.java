package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A program's class extends one of the JDK's that locks in synchronized methods (JDK 25's buffered streams). The run took the
 * object's monitor for a call by the JDK's type even where the program's own code ran: a DEADLOCK that no JVM has. And it took
 * none for {@code super.write(..)}, or for an inherited method called by the program's type: LOST_CONTROL.
 */
@Tag("reproducer")
class OverriddenMonitorsTest {
    @ParameterizedTest
    @ValueSource(
            strings = {
                "overrideByTheJdksType",
                "readByTheJdksType",
                "overrideByAnotherMethod",
                "overrideByItsOwnTypesOtherMethod"
            })
    void anOverrideHoldsNoLockOfTheJdks(String program) {
        assertEquals(Set.of("met"), outcomes(program));
    }

    @ParameterizedTest
    @ValueSource(strings = {"superByItsOwnType", "superByTheJdksType", "superTwoLevelsDown", "inheritedByItsOwnType"})
    void theJdksCodeHoldsItsLock(String program) {
        assertEquals(Set.of("at once 1"), outcomes(program));
    }

    private static Set<String> outcomes(String program) {
        SearchResult found = Scenario.of(examples.OverriddenMonitors.class, program)
                .search()
                .bound(1)
                .run();
        assertTrue(found.complete());
        return found.outcomes().keySet();
    }
}
