package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import examples.jdk.SharedCollections;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.sandbox.JdkTable;
import org.junit.jupiter.api.Test;

/**
 * An edition carries its JDK table ({@link Edition}, {@link JdkTable}): a run under a table that differs only by
 * {@code java.util.HashMap THREAD_SAFE} differs, while a run and a replay under 2026-12's still end CONCURRENT_USE, in
 * the same JVM. The test's table stands for a later edition's: each table's answers are cached on it, not per JVM.
 */
class EditionTest {
    /** 2026-12's table, but for HashMap: a call into one synchronises, so it is THREAD_SAFE, its use not checked. */
    private static final JdkTable HASH_MAP_THREAD_SAFE = JdkTable.E2026_12_TABLE.with("test", "java.util.HashMap sync");

    private static Scenario unlockedPuts() {
        return Scenario.of(SharedCollections.class, "unlockedPuts");
    }

    @Test
    void anOldScheduleReplaysUnderItsOwnTable() {
        Outcome dated = unlockedPuts().run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, dated.kind(), dated.toString());

        Outcome other = unlockedPuts().jdkTable(HASH_MAP_THREAD_SAFE).run(Oracle.usual());
        assertNotEquals(Outcome.Kind.CONCURRENT_USE, other.kind(), other.toString());

        Outcome replayed = unlockedPuts().replay(dated.schedule());
        assertEquals(dated.kind(), replayed.kind(), replayed.toString());
        assertEquals(dated.detail(), replayed.detail());
    }

    @Test
    void twoEditionsInOneJvm() {
        for (int i = 0; i < 2; i++) {
            assertEquals(Outcome.Kind.CONCURRENT_USE, unlockedPuts().run(Oracle.usual()).kind());
            assertNotEquals(
                    Outcome.Kind.CONCURRENT_USE,
                    unlockedPuts().jdkTable(HASH_MAP_THREAD_SAFE).run(Oracle.usual()).kind());
        }
    }
}
