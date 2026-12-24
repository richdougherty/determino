package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.FieldUpdates;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** {@code AtomicReferenceFieldUpdater.updateAndGet} and the like, of a field that holds one of the JDK's collections. */
@Tag("reproducer")
class FieldUpdatesTest {
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void whatTheFunctionGivesIsWhatTheFieldHolds(MemoryModel model) throws Exception {
        assertEquals(
                FieldUpdates.each(),
                Scenario.of(FieldUpdates.class, "each")
                        .memoryModel(model)
                        .run(Oracle.usual())
                        .label());
    }

    @Test
    void anUpdateIsAtomic() {
        SearchResult found = Scenario.of(FieldUpdates.class, "both").search().bound(2).run();
        assertTrue(found.complete(), found::summary);
        assertEquals(Set.of("2"), found.outcomes().keySet());
    }
}
